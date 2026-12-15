"""Behaviour tests for scripts/deploy.py (run: python3 -m unittest discover -s scripts)."""

import contextlib
import io
import argparse
import json
import re
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import deploy  # noqa: E402
import upload_migration  # noqa: E402

SPECIAL = "p@ss $(id) `x` \"q\" \\b # ;&|"


def valid_env(**overrides: str) -> dict:
    env = {
        "ADMIN_EMAIL": "owner@example.test",
        "ADMIN_PASSWORD": "admin-" + SPECIAL,
        "JWT_SECRET": "j" * 40,
        "INTERNAL_API_KEY": "internal-key-value",
        "POSTGRES_DB": "jobs_db",
        "POSTGRES_USER": "jobs_user",
        "POSTGRES_PASSWORD": "pg-" + SPECIAL,
        "RABBITMQ_USERNAME": "mq_user",
        "RABBITMQ_PASSWORD": "mq-" + SPECIAL,
        "REDIS_PASSWORD": "redis-" + SPECIAL,
        "MINIO_ACCESS_KEY": "minio_user",
        "MINIO_SECRET_KEY": "minio-" + SPECIAL,
        "MINIO_MODEL_BUCKET": "ai-models",
        "LLM_TEXT_MODEL": "gemini/gemini-2.5-flash",
        "GEMINI_API_KEY": "gemini-test-key",
    }
    env.update(overrides)
    return env


def compose_services(env: dict) -> dict:
    args = argparse.Namespace(project="modecheck", image_prefix="localhost/", image_tag="", values=[])
    with tempfile.TemporaryDirectory() as directory:
        command, process = deploy.compose_environment(args, env, Path(directory))
        rendered = subprocess.run(command + ["config", "--format", "json"],
                                  env=process, capture_output=True, text=True, check=True).stdout
    return json.loads(rendered)["services"]


class EnvFileTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = Path(tempfile.mkdtemp())

    def write(self, text: str) -> Path:
        path = self.tmp / "private.env"
        path.write_text(text)
        return path

    def test_values_are_literal_and_never_evaluated_by_a_shell(self) -> None:
        marker = self.tmp / "executed"
        path = self.write(
            f"# comment\n\nREDIS_PASSWORD=$(touch {marker}) `id` ${{HOME}} a=b\n"
        )

        env = deploy.read_env(path)

        self.assertEqual(env["REDIS_PASSWORD"], f"$(touch {marker}) `id` ${{HOME}} a=b")
        self.assertFalse(marker.exists())

    def test_one_pair_of_surrounding_quotes_is_removed(self) -> None:
        env = deploy.read_env(self.write("A='x y'\nB=\"z\"\nC='unbalanced\n"))

        self.assertEqual(env, {"A": "x y", "B": "z", "C": "'unbalanced"})

    def test_duplicate_keys_are_rejected_without_printing_values(self) -> None:
        path = self.write("REDIS_PASSWORD=first\nREDIS_PASSWORD=second\n")

        with self.assertRaises(deploy.DeployError) as raised:
            deploy.read_env(path)

        self.assertIn("REDIS_PASSWORD", str(raised.exception))
        self.assertNotIn("second", str(raised.exception))

    def test_init_creates_private_random_credentials_once(self) -> None:
        template = self.write(
            "ADMIN_EMAIL=admin@example.com\nADMIN_PASSWORD=\nJWT_SECRET=\n"
            "INTERNAL_API_KEY=\nPOSTGRES_PASSWORD=\nRABBITMQ_PASSWORD=\n"
            "REDIS_PASSWORD=\nMINIO_SECRET_KEY=\nPOSTGRES_DB=jobs\nOPENAI_API_KEY=\n"
        )
        target = self.tmp / "new.env"

        deploy.init_env(target, "owner@example.test", template)

        env = deploy.read_env(target)
        self.assertEqual(stat.S_IMODE(target.stat().st_mode), 0o600)
        self.assertEqual(env["ADMIN_EMAIL"], "owner@example.test")
        self.assertEqual(env["POSTGRES_DB"], "jobs")
        self.assertEqual(env["OPENAI_API_KEY"], "")
        generated = [env[key] for key in deploy.GENERATED_KEYS if key in env]
        self.assertEqual(len(set(generated)), len(generated))
        self.assertTrue(all(len(value) >= 24 for value in generated))

        before = target.read_text()
        with self.assertRaises(deploy.DeployError):
            deploy.init_env(target, "owner@example.test", template)
        self.assertEqual(target.read_text(), before)


class ValidationTest(unittest.TestCase):
    def test_complete_configuration_passes(self) -> None:
        self.assertEqual(deploy.validate(valid_env()), [])

    def test_missing_and_empty_required_keys_are_reported_by_name(self) -> None:
        env = valid_env(REDIS_PASSWORD="")
        del env["ADMIN_PASSWORD"]

        problems = " ".join(deploy.validate(env))

        self.assertIn("REDIS_PASSWORD", problems)
        self.assertIn("ADMIN_PASSWORD", problems)

    def test_former_default_passwords_are_rejected(self) -> None:
        for key, value in (
            ("POSTGRES_PASSWORD", "resume_pass"),
            ("RABBITMQ_PASSWORD", "guest"),
            ("MINIO_SECRET_KEY", "minioadmin123"),
            ("JWT_SECRET", "change-this-to-a-long-random-secret-at-least-32-characters"),
        ):
            with self.subTest(key=key):
                self.assertIn(key, " ".join(deploy.validate(valid_env(**{key: value}))))

    def test_conflicting_alias_is_rejected_and_matching_alias_is_allowed(self) -> None:
        conflict = valid_env(RABBITMQ_DEFAULT_PASS="something-else")

        problems = " ".join(deploy.validate(conflict))

        self.assertIn("RABBITMQ_DEFAULT_PASS", problems)
        self.assertNotIn("something-else", problems)
        matching = valid_env(SPRING_DATASOURCE_USERNAME="jobs_user")
        self.assertEqual(deploy.validate(matching), [])

    def test_the_enabled_text_provider_needs_its_key(self) -> None:
        env = valid_env(LLM_TEXT_MODEL="openai/some-model", OPENAI_API_KEY="")

        self.assertIn("OPENAI_API_KEY", " ".join(deploy.validate(env)))

    def test_database_identifiers_and_secret_lengths_are_checked(self) -> None:
        problems = " ".join(
            deploy.validate(valid_env(POSTGRES_DB="a b", JWT_SECRET="short"))
        )

        self.assertIn("POSTGRES_DB", problems)
        self.assertIn("JWT_SECRET", problems)


class DatabaseUpgradeSettingsTest(unittest.TestCase):
    """The same refusals the backend raises, reported before anything is created."""

    def test_settings_that_skip_or_falsify_the_upgrade_are_refused(self) -> None:
        unsafe = (
            {"SPRING_PROFILES_ACTIVE": "prod", "SPRING_FLYWAY_ENABLED": "false"},
            {"FLYWAY_BASELINE_ON_MIGRATE": "true"},
            {"SPRING_FLYWAY_BASELINE_ON_MIGRATE": "TRUE"},
            {"FLYWAY_BASELINE_VERSION": "32"},
            {"SPRING_FLYWAY_BASELINE_VERSION": "24"},
            {"SPRING_FLYWAY_TARGET": "32"},
            {"SPRING_FLYWAY_TABLE": "other"},
            {"SPRING_FLYWAY_SCHEMAS": "other"},
            {"SPRING_FLYWAY_DEFAULT_SCHEMA": "other"},
            {"SPRING_FLYWAY_LOCATIONS": "classpath:other"},
        )
        for overrides in unsafe:
            with self.subTest(overrides=overrides):
                problems = " ".join(deploy.validate(valid_env(**overrides)))
                self.assertIn("remove", problems)
                self.assertIn("FLYWAY", problems)

    def test_harmless_leftovers_are_accepted(self) -> None:
        env = valid_env(SPRING_PROFILES_ACTIVE="dev", SPRING_FLYWAY_ENABLED="false",
                        FLYWAY_BASELINE_ON_MIGRATE="false", FLYWAY_BASELINE_VERSION="")

        self.assertEqual(deploy.validate(env), [])

    def test_the_example_file_can_be_switched_to_production(self) -> None:
        example = deploy.read_env(deploy.REPO / ".env.example")
        upgrade_keys = {key: value for key, value in example.items() if "FLYWAY" in key}

        self.assertEqual(deploy.validate(valid_env(SPRING_PROFILES_ACTIVE="prod", **upgrade_keys)), [])



class RuntimeModeTest(unittest.TestCase):
    """SPRING_PROFILES_ACTIVE is the one source of the dev or production mode."""

    def problems(self, **overrides: str) -> str:
        return " ".join(deploy.validate(valid_env(**overrides)))

    def test_an_ai_mode_that_contradicts_the_backend_profile_is_refused(self) -> None:
        for overrides in ({"SPRING_PROFILES_ACTIVE": "prod", "ENV": "dev"},
                          {"SPRING_PROFILES_ACTIVE": "dev", "ENV": "prod"},
                          {"SPRING_PROFILES_ACTIVE": "", "ENV": "prod"}):
            with self.subTest(overrides=overrides):
                self.assertIn("ENV", self.problems(**overrides))

    def test_a_matching_or_absent_ai_mode_is_accepted(self) -> None:
        for overrides in ({"SPRING_PROFILES_ACTIVE": "prod", "ENV": "prod"},
                          {"SPRING_PROFILES_ACTIVE": "prod"}, {"ENV": "dev"}):
            with self.subTest(overrides=overrides):
                self.assertEqual(self.problems(**overrides), "")

    def test_production_refuses_the_development_token_lifetime(self) -> None:
        text = self.problems(SPRING_PROFILES_ACTIVE="prod", JWT_ACCESS_EXPIRATION="86400000")

        self.assertIn("JWT_ACCESS_EXPIRATION", text)
        self.assertEqual(self.problems(JWT_ACCESS_EXPIRATION="86400000"), "")
        self.assertEqual(self.problems(SPRING_PROFILES_ACTIVE="prod", JWT_ACCESS_EXPIRATION="900000"), "")

    def test_the_example_file_keeps_the_production_token_lifetime(self) -> None:
        example = deploy.read_env(deploy.REPO / ".env.example")

        self.assertNotIn("JWT_ACCESS_EXPIRATION", example)

    def test_compose_gives_the_ai_processes_the_backend_mode(self) -> None:
        for profile in ("prod", "dev"):
            with self.subTest(profile=profile):
                services = compose_services(valid_env(SPRING_PROFILES_ACTIVE=profile))
                for name in ("ai-service", "ai-worker"):
                    self.assertEqual(services[name]["environment"]["ENV"], profile)


class BrokerSettingsTest(unittest.TestCase):
    """Only plain AMQP on the default virtual host is supported."""

    def test_unsupported_broker_settings_are_refused(self) -> None:
        unsupported = (
            {"SPRING_RABBITMQ_SSL_ENABLED": "true"},
            {"SPRING_RABBITMQ_VIRTUAL_HOST": "tenant"},
            {"RABBITMQ_VHOST": "tenant"},
            {"SPRING_RABBITMQ_ADDRESSES": "amqps://user:secret-pw@host"},
            {"RABBITMQ_URL": "amqp://host"},
            {"RABBITMQ_HOST": "amqps://mq.example.test"},
            {"RABBITMQ_HOST": "mq.example.test:5672"},
            {"RABBITMQ_PORT": "5671"},
            {"RABBITMQ_PORT": "0"},
            {"RABBITMQ_PORT": "70000"},
            {"RABBITMQ_PORT": "amqp"},
            {"RABBITMQ_HOST": "a.example.test", "SPRING_RABBITMQ_HOST": "b.example.test"},
            {"RABBITMQ_PORT": "5672", "SPRING_RABBITMQ_PORT": "5673"},
        )
        for overrides in unsupported:
            with self.subTest(overrides=overrides):
                text = " ".join(deploy.validate(valid_env(**overrides)))
                self.assertIn("RABBITMQ", text)
                self.assertNotIn("secret-pw", text)

    def test_a_plain_broker_on_another_port_is_accepted(self) -> None:
        env = valid_env(RABBITMQ_HOST="mq.example.test", RABBITMQ_PORT="5680",
                        SPRING_RABBITMQ_VIRTUAL_HOST="/", SPRING_RABBITMQ_SSL_ENABLED="false")

        self.assertEqual(deploy.validate(env), [])


class StorageSettingsTest(unittest.TestCase):
    def test_storage_without_an_adapter_is_refused(self) -> None:
        for value in ("s3", "oss", "ftp"):
            with self.subTest(value=value):
                self.assertIn("STORAGE_TYPE", " ".join(deploy.validate(valid_env(STORAGE_TYPE=value))))

    def test_uploads_and_models_need_separate_buckets(self) -> None:
        env = valid_env(MINIO_BUCKET_NAME="shared", MINIO_MODEL_BUCKET="shared")

        self.assertIn("MINIO_BUCKET_NAME", " ".join(deploy.validate(env)))


class ComposeFilesTest(unittest.TestCase):
    def test_each_service_receives_only_the_credentials_it_uses(self) -> None:
        env = valid_env(SMTP_PASSWORD="smtp-secret")

        backend = deploy.service_env("backend", env)
        ai = deploy.service_env("ai", env)

        self.assertIn("JWT_SECRET", backend)
        self.assertNotIn("GEMINI_API_KEY", backend)
        self.assertIn("GEMINI_API_KEY", ai)
        for key in ("JWT_SECRET", "ADMIN_PASSWORD", "SMTP_PASSWORD", "POSTGRES_PASSWORD"):
            self.assertNotIn(key, ai)

    def test_the_backend_receives_the_account_purge_switch(self) -> None:
        env = valid_env(ACCOUNT_PURGE_ENABLED="true")

        self.assertEqual(deploy.service_env("backend", env)["ACCOUNT_PURGE_ENABLED"], "true")

    def test_database_upgrade_runs_from_the_backend_image_before_the_backend(self) -> None:
        env = valid_env(SPRING_PROFILES_ACTIVE="prod", LLM_EMBEDDING_MODEL_DIMENSION="768",
                        FLYWAY_BASELINE_ON_MIGRATE="false")
        args = argparse.Namespace(project="upgradecheck", image_prefix="localhost/", image_tag="", values=[])
        with tempfile.TemporaryDirectory() as directory:
            command, process = deploy.compose_environment(args, env, Path(directory))
            services = json.loads(subprocess.run(
                command + ["config", "--format", "json"],
                env=process, capture_output=True, text=True, check=True,
            ).stdout)["services"]

        upgrade, backend = services["db-migrate"], services["backend"]
        self.assertEqual(upgrade["image"], backend["image"])
        # Naming the class makes an image built before this upgrade path fail instead of starting the old app.
        self.assertIn("-Dloader.main=io.jobcopilot.resumeassistant.configuration.schema.SchemaUpgradeCommand",
                      upgrade["command"])
        self.assertEqual(backend["depends_on"]["db-migrate"]["condition"], "service_completed_successfully")
        for key in ("SPRING_PROFILES_ACTIVE", "SPRING_DATASOURCE_URL", "LLM_EMBEDDING_MODEL_DIMENSION",
                    "FLYWAY_BASELINE_ON_MIGRATE"):
            self.assertEqual(upgrade["environment"][key], backend["environment"][key], key)
        self.assertNotIn("FLYWAY_BASELINE_VERSION", backend["environment"])

    def test_compose_reads_special_characters_back_unchanged(self) -> None:
        directory = Path(tempfile.mkdtemp())
        env_file = directory / "c.env"
        deploy.write_compose_env(env_file, {"VALUE": SPECIAL})
        (directory / "docker-compose.yml").write_text(
            "services:\n  s:\n    image: x\n    env_file: [c.env]\n"
        )

        rendered = subprocess.run(
            [*deploy.compose_binary(), "config", "--format", "json"],
            cwd=directory,
            capture_output=True,
            text=True,
            check=True,
        ).stdout

        value = json.loads(rendered)["services"]["s"]["environment"]["VALUE"]
        # `config` re-escapes dollars so its own output can be fed back in.
        self.assertEqual(value.replace("$$", "$"), SPECIAL)

    def test_values_compose_cannot_quote_are_refused(self) -> None:
        with self.assertRaises(deploy.DeployError):
            deploy.write_compose_env(Path(tempfile.mkdtemp()) / "e", {"K": "it's"})


class ClusterSecretTest(unittest.TestCase):
    def test_secret_holds_canonical_credentials_and_no_compose_addresses(self) -> None:
        env = valid_env(REDIS_HOST="redis", MINIO_ENDPOINT="http://minio:9000",
                        OPENAI_API_KEY="", RABBITMQ_DEFAULT_USER="mq_user")

        data = deploy.secret_data(env)

        self.assertEqual(data["POSTGRES_PASSWORD"], env["POSTGRES_PASSWORD"])
        for key in ("REDIS_HOST", "MINIO_ENDPOINT", "OPENAI_API_KEY",
                    "RABBITMQ_DEFAULT_USER", "SPRING_DATASOURCE_PASSWORD"):
            self.assertNotIn(key, data)

    def test_changed_credentials_of_an_existing_secret_are_refused(self) -> None:
        current = deploy.secret_data(valid_env())
        wanted = deploy.secret_data(valid_env(POSTGRES_PASSWORD="rotated-value-123"))

        with self.assertRaises(deploy.DeployError) as raised:
            deploy.check_existing_secret(current, wanted)

        self.assertIn("POSTGRES_PASSWORD", str(raised.exception))
        self.assertNotIn("rotated-value-123", str(raised.exception))

    def test_provider_keys_of_an_existing_secret_may_change(self) -> None:
        current = deploy.secret_data(valid_env())
        wanted = deploy.secret_data(valid_env(GEMINI_API_KEY="another-key"))

        deploy.check_existing_secret(current, wanted)


class FakeCluster(deploy.Cluster):
    """Answers lookups from a dictionary instead of calling kubectl."""

    def __init__(self, secrets_by_name: dict, volumes: str = "") -> None:
        super().__init__("kubectl", "ns")
        self.secrets_by_name, self.volumes, self.applied = secrets_by_name, volumes, []

    def find(self, *args: str):
        found = self.secrets_by_name.get(args[1])
        return None if found is None else deploy.as_secret(*found)

    def kubectl(self, *args: str, **kwargs) -> str:
        return self.volumes

    def apply(self, manifest: str) -> None:
        self.applied.append(manifest)


class WorkloadCluster(deploy.Cluster):
    """Lists workloads with the given field managers and records how manifests are applied."""

    def __init__(self, managers: list) -> None:
        super().__init__("kubectl", "ns")
        self.managers, self.calls = managers, []

    def kubectl(self, *args: str, **kwargs) -> str:
        self.calls.append(args)
        if args[0] == "get":
            fields = [{"manager": name} for name in self.managers]
            return json.dumps({"items": [{"metadata": {"managedFields": fields}}]})
        return ""


class ClientSideInstallationTest(unittest.TestCase):
    def applies(self, managers: list) -> list:
        cluster = WorkloadCluster(managers)
        cluster.apply_workloads("manifest")
        return [args for args in cluster.calls if args[0] == "apply"]

    def test_objects_from_a_plain_kubectl_apply_are_merged_client_side_first(self) -> None:
        # Server-side apply alone keeps the old owner's fields, so env `value` collides with `valueFrom`.
        first, second = self.applies(["kubectl-client-side-apply", "kube-controller-manager"])

        self.assertNotIn("--server-side", first)
        self.assertIn("--server-side", second)

    def test_other_installations_are_only_applied_server_side(self) -> None:
        for managers in ([], ["kubectl", "kube-controller-manager"]):
            with self.subTest(managers=managers):
                (only,) = self.applies(managers)
                self.assertIn("--server-side", only)


def ensure(cluster: deploy.Cluster, env: dict, name: str, previous, rotated: bool,
           owed: set = frozenset()) -> None:
    found, current = cluster.check_secret(env, name, previous, rotated)
    cluster.write_secret(env, name, found, current, "salt", set(owed))


class SecretMigrationTest(unittest.TestCase):
    def test_redis_authentication_can_be_added_to_an_older_installation(self) -> None:
        current = deploy.secret_data(valid_env())
        current["REDIS_PASSWORD"] = ""

        deploy.check_existing_secret(current, deploy.secret_data(valid_env()))

    def test_volumes_without_their_secret_are_not_given_new_credentials(self) -> None:
        cluster = FakeCluster({}, volumes="persistentvolumeclaim/data")

        with self.assertRaises(deploy.DeployError):
            ensure(cluster, valid_env(), "jobcopilot-secrets", None, False)
        self.assertEqual(cluster.applied, [])

    def test_credentials_are_carried_over_from_a_named_previous_secret(self) -> None:
        old = (deploy.secret_data(valid_env()), {})
        cluster = FakeCluster({"old": old}, volumes="persistentvolumeclaim/data")

        ensure(cluster, valid_env(), "jobcopilot-secrets", "old", False)
        self.assertEqual(len(cluster.applied), 1)

        other = valid_env(POSTGRES_PASSWORD="different-value-123")
        with self.assertRaises(deploy.DeployError):
            ensure(cluster, other, "jobcopilot-secrets", "old", False)

    def test_a_secret_owned_by_a_helm_release_is_not_taken_over(self) -> None:
        owned = (deploy.secret_data(valid_env()), {"app.kubernetes.io/managed-by": "Helm"})
        cluster = FakeCluster({"jc-secrets": owned})

        with self.assertRaises(deploy.DeployError):
            ensure(cluster, valid_env(), "jc-secrets", None, False)

    def annotations(self, cluster: FakeCluster) -> dict:
        return json.loads(cluster.applied[0])["metadata"]["annotations"]

    def test_an_owed_restart_is_recorded_with_the_new_values(self) -> None:
        cluster = FakeCluster({"s": (deploy.secret_data(valid_env()), {})})

        ensure(cluster, valid_env(GEMINI_API_KEY="another-key"), "s", None, False, {"ai-service"})

        self.assertEqual(self.annotations(cluster)[deploy.RESTART_PENDING], "ai-service")

    def test_a_rerun_without_changes_writes_nothing(self) -> None:
        installed = json.loads(deploy.secret_manifest(valid_env(), "ns", "s", {deploy.CONFIG_SALT: "salt"}))
        cluster = FakeCluster({"s": (deploy.decode_secret(installed), {},
                                     installed["metadata"]["annotations"])})

        ensure(cluster, valid_env(), "s", None, False)

        self.assertEqual(cluster.applied, [])

    def test_a_restart_recorded_by_the_previous_release_stays_owed(self) -> None:
        owed = deploy.pending_restarts({deploy.RESTART_PENDING: "true"})

        self.assertEqual(owed, {"backend", "ai-service", "ai-worker"})

    def test_removing_an_optional_key_updates_the_secret(self) -> None:
        before = valid_env(SMTP_USERNAME="mailer")
        installed = json.loads(deploy.secret_manifest(before, "ns", "s"))
        cluster = FakeCluster({"s": (deploy.decode_secret(installed), {},
                                     installed["metadata"]["annotations"])})

        ensure(cluster, valid_env(), "s", None, False)
        applied = json.loads(cluster.applied[0])
        # Server-side apply only prunes keys it tracks, which stringData keys are not.
        self.assertNotIn("stringData", applied)
        self.assertNotIn("SMTP_USERNAME", applied["data"])


class ComposeDataTest(unittest.TestCase):
    def previous(self, directory: str, env: dict) -> Path:
        path = Path(directory) / "compose.env"
        deploy.write_compose_env(path, env)
        return path

    def test_existing_volumes_need_the_credentials_they_were_created_with(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            missing = Path(directory) / "absent.env"
            with self.assertRaises(deploy.DeployError):
                deploy.check_compose_credentials(missing, True, valid_env(), False)
            deploy.check_compose_credentials(missing, False, valid_env(), False)
            deploy.check_compose_credentials(missing, True, valid_env(), True)

            previous = self.previous(directory, valid_env())
            deploy.check_compose_credentials(previous, True, valid_env(), False)
            other = valid_env(POSTGRES_PASSWORD="different-value-123")
            with self.assertRaises(deploy.DeployError):
                deploy.check_compose_credentials(previous, True, other, False)

    def test_the_ai_service_keeps_the_environment_mode(self) -> None:
        self.assertEqual(deploy.service_env("ai", valid_env(ENV="prod"))["ENV"], "prod")


class ClusterSettingsTest(unittest.TestCase):
    """What the private file says must be what the cluster runs, or nothing is changed."""

    RENDERED = {"SPRING_PROFILES_ACTIVE": "dev", "RABBITMQ_HOST": "jc-rabbitmq", "RABBITMQ_PORT": "5672"}

    def test_compose_only_keys_never_override_cluster_values(self) -> None:
        env = valid_env(ENV="", RABBITMQ_HOST="rabbitmq", RABBITMQ_PORT="5672",
                        SPRING_RABBITMQ_HOST="", STORAGE_TYPE="")
        data = deploy.secret_data(valid_env(STORAGE_TYPE="local", ENV="dev", SPRING_RABBITMQ_HOST="h",
                                            SPRING_RABBITMQ_PORT="1", SPRING_PROFILES_ACTIVE="dev"))

        self.assertEqual(deploy.cluster_mode(env, self.RENDERED), "dev")
        for key in ("STORAGE_TYPE", "ENV", "SPRING_RABBITMQ_HOST", "SPRING_RABBITMQ_PORT",
                    "SPRING_PROFILES_ACTIVE"):
            self.assertNotIn(key, data)

    def test_the_stated_profile_reaches_the_cluster(self) -> None:
        self.assertEqual(deploy.cluster_mode(valid_env(SPRING_PROFILES_ACTIVE="prod"), self.RENDERED), "prod")
        production = {**self.RENDERED, "SPRING_PROFILES_ACTIVE": "prod"}
        self.assertEqual(deploy.cluster_mode(valid_env(), production), "prod")

    def test_contradicting_sources_are_refused(self) -> None:
        production = {**self.RENDERED, "SPRING_PROFILES_ACTIVE": "prod"}
        refused = (
            (valid_env(SPRING_PROFILES_ACTIVE="dev"), production, "SPRING_PROFILES_ACTIVE"),
            (valid_env(ENV="dev"), production, "ENV"),
            (valid_env(JWT_ACCESS_EXPIRATION="86400000"), production, "JWT_ACCESS_EXPIRATION"),
            (valid_env(STORAGE_TYPE="local"), self.RENDERED, "STORAGE_TYPE"),
            (valid_env(RABBITMQ_HOST="mq.example.test"), self.RENDERED, "RABBITMQ_HOST"),
            (valid_env(RABBITMQ_PORT="5680"), self.RENDERED, "RABBITMQ_PORT"),
        )
        for env, rendered, key in refused:
            with self.subTest(key=key), self.assertRaisesRegex(deploy.DeployError, key):
                deploy.cluster_mode(env, rendered)


def values(secret: dict = None, config: dict = None) -> dict:
    return {"secret": {**deploy.secret_data(valid_env()), **(secret or {})},
            "config": {"LLM_TEXT_MODEL": "gemini/a", "SPRING_PROFILES_ACTIVE": "dev", **(config or {})}}


class TargetedRestartTest(unittest.TestCase):
    ALL = ("backend", "ai-service", "ai-worker", "frontend", "postgres", "rabbitmq", "redis", "minio")

    def stamps(self, live: dict, desired: dict, pending=(), annotated=None) -> dict:
        workloads = [deploy.Workload("Deployment", f"jc-{name}", name, (annotated or {}).get(name))
                     for name in self.ALL]
        return deploy.restart_stamps(workloads, "salt", live, desired, set(pending))

    def restarted(self, **desired) -> set:
        return set(self.stamps(values(), values(**desired)))

    def test_only_the_consumers_of_a_changed_key_are_restarted(self) -> None:
        self.assertEqual(self.restarted(secret={"GEMINI_API_KEY": "new"}), {"ai-service", "ai-worker"})
        self.assertEqual(self.restarted(secret={"JWT_SECRET": "k" * 40}), {"backend"})
        self.assertEqual(self.restarted(config={"LLM_TEXT_MODEL": "gemini/b"}), {"ai-service", "ai-worker"})
        self.assertEqual(self.restarted(config={"SPRING_PROFILES_ACTIVE": "prod"}),
                         {"backend", "ai-service", "ai-worker"})
        self.assertEqual(self.restarted(secret={"REDIS_PASSWORD": "rotated"}),
                         {"backend", "ai-service", "ai-worker", "redis"})

    def test_every_documented_secret_setting_restarts_some_workload(self) -> None:
        keys = re.findall(r"^#? ?([A-Z][A-Z0-9_]+)=", (Path(__file__).resolve().parents[1] / ".env.example").read_text(), re.M)
        secret = deploy.secret_data({key: "x" for key in keys})

        orphans = [k for k in secret if not any(deploy.consumes(c, k) for c in deploy.COMPONENT_VALUES)]

        self.assertEqual(orphans, [])

    def test_no_change_restarts_nothing_and_keeps_earlier_stamps(self) -> None:
        self.assertEqual(self.stamps(values(), values()), {})
        first = self.stamps(values(), values(secret={"GEMINI_API_KEY": "new"}))

        changed = values(secret={"GEMINI_API_KEY": "new"})
        self.assertEqual(self.stamps(changed, changed, annotated=first), first)

    def test_an_owed_restart_is_repeated_until_it_succeeds(self) -> None:
        desired = values(secret={"GEMINI_API_KEY": "new"})

        self.assertEqual(set(self.stamps(desired, desired, pending={"ai-worker"})), {"ai-worker"})

    def test_a_stamp_does_not_reveal_the_values_it_covers(self) -> None:
        stamp = self.stamps(values(), values(secret={"JWT_SECRET": "k" * 40}))["backend"]

        self.assertRegex(stamp, r"^[0-9a-f]{32}$")
        workloads = [deploy.Workload("Deployment", "jc-backend", "backend", None)]
        other = deploy.restart_stamps(workloads, "other salt", values(),
                                      values(secret={"JWT_SECRET": "k" * 40}), set())
        self.assertNotEqual(stamp, other["backend"])


class ProtectedUpgradeTest(unittest.TestCase):
    def test_pod_local_uploads_stop_the_deploy_before_anything_is_changed(self) -> None:
        calls = []

        class Recording(deploy.Cluster):
            def kubectl(self, *args, **kwargs) -> str:
                calls.append(args)
                if args[:2] == ("get", "pods"):
                    return json.dumps({"items": [{
                        "metadata": {"name": "old-backend", "uid": "1"}, "status": {"phase": "Running"},
                        "spec": {"containers": [{"image": "old", "env": [
                            {"name": "STORAGE_TYPE", "value": "local"}]}]}}]})
                return ""

        args = deploy.build_parser().parse_args(
            ["up", "--mode", "helm", "--env-file", "unused", "--image-tag", "new"])
        with mock.patch.object(deploy, "Cluster", Recording), \
                mock.patch.object(deploy, "render_desired", return_value=values()["config"]), \
                mock.patch.object(upload_migration.ClusterPods, "_run_in", return_value=b"/app/uploads/resumes"), \
                mock.patch.object(deploy, "run", side_effect=AssertionError("must not deploy")):
            with self.assertRaisesRegex(deploy.DeployError, "upload_migration"):
                deploy.deploy_cluster(args, valid_env(), "dev")

        self.assertEqual({call[0] for call in calls}, {"get"})


class ClusterOverrideTest(unittest.TestCase):
    def test_the_compose_attachment_host_does_not_override_the_templates(self) -> None:
        data = deploy.secret_data(valid_env(AI_ATTACHMENT_ALLOWED_HOSTS="minio"))

        self.assertNotIn("AI_ATTACHMENT_ALLOWED_HOSTS", data)

    def test_a_running_production_installation_is_not_turned_into_development(self) -> None:
        with self.assertRaisesRegex(deploy.DeployError, "production"):
            deploy.check_downgrade({}, "dev", {"SPRING_PROFILES_ACTIVE": "prod"})

        deploy.check_downgrade({"SPRING_PROFILES_ACTIVE": "dev"}, "dev", {"SPRING_PROFILES_ACTIVE": "prod"})
        deploy.check_downgrade({}, "prod", {"SPRING_PROFILES_ACTIVE": "prod"})
        deploy.check_downgrade({}, "dev", {})


class CommandLineTest(unittest.TestCase):
    def test_validate_fails_before_touching_anything_and_hides_values(self) -> None:
        directory = Path(tempfile.mkdtemp())
        env_file = directory / "p.env"
        env_file.write_text("ADMIN_PASSWORD=visible-nowhere\n")
        output = io.StringIO()

        with contextlib.redirect_stderr(output), mock.patch.object(
            subprocess, "run", side_effect=AssertionError("must not run commands")
        ):
            code = deploy.main(
                ["validate", "--mode", "helm", "--env-file", str(env_file)]
            )

        self.assertEqual(code, 1)
        self.assertIn("REDIS_PASSWORD", output.getvalue())
        self.assertNotIn("visible-nowhere", output.getvalue())


class ComposeProjectRecordTest(unittest.TestCase):
    def deploy(self, directory: str, project: str, env: dict, volumes: bool) -> None:
        args = deploy.build_parser().parse_args(
            ["up", "--mode", "compose", "--env-file", str(Path(directory) / "private.env"),
             "--project", project])
        with mock.patch.object(deploy, "run", return_value=""), \
                mock.patch.object(deploy, "compose_has_volumes", return_value=volumes), \
                mock.patch("builtins.print"):
            deploy.deploy_compose(args, env)

    def test_a_second_project_does_not_vouch_for_the_volumes_of_the_first(self) -> None:
        changed = valid_env(POSTGRES_PASSWORD="different-value-123")
        with tempfile.TemporaryDirectory() as directory:
            self.deploy(directory, "first", valid_env(), volumes=False)
            self.deploy(directory, "second", changed, volumes=False)

            with self.assertRaises(deploy.DeployError):
                self.deploy(directory, "first", changed, volumes=True)
            self.deploy(directory, "first", valid_env(), volumes=True)


class YamlOptionsTest(unittest.TestCase):
    def test_extra_values_are_refused_rather_than_ignored_for_plain_yaml(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "private.env"
            target.write_text("".join(f"{k}={v}\n" for k, v in valid_env().items()))
            args = deploy.build_parser().parse_args(
                ["validate", "--mode", "yaml", "--env-file", str(target), "--values", "x.yaml"])

            with self.assertRaisesRegex(deploy.DeployError, "--values"):
                deploy.execute(args)


if __name__ == "__main__":
    os.chdir(Path(__file__).resolve().parent.parent)
    unittest.main()
