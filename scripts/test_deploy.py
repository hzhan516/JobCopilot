"""Behaviour tests for scripts/deploy.py (run: python3 -m unittest discover -s scripts)."""

import contextlib
import io
import argparse
import json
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


class SecretMigrationTest(unittest.TestCase):
    def test_redis_authentication_can_be_added_to_an_older_installation(self) -> None:
        current = deploy.secret_data(valid_env())
        current["REDIS_PASSWORD"] = ""

        deploy.check_existing_secret(current, deploy.secret_data(valid_env()))

    def test_volumes_without_their_secret_are_not_given_new_credentials(self) -> None:
        cluster = FakeCluster({}, volumes="persistentvolumeclaim/data")

        with self.assertRaises(deploy.DeployError):
            cluster.ensure_secret(valid_env(), "jobcopilot-secrets", None, False)
        self.assertEqual(cluster.applied, [])

    def test_credentials_are_carried_over_from_a_named_previous_secret(self) -> None:
        old = (deploy.secret_data(valid_env()), {})
        cluster = FakeCluster({"old": old}, volumes="persistentvolumeclaim/data")

        cluster.ensure_secret(valid_env(), "jobcopilot-secrets", "old", False)
        self.assertEqual(len(cluster.applied), 1)

        other = valid_env(POSTGRES_PASSWORD="different-value-123")
        with self.assertRaises(deploy.DeployError):
            cluster.ensure_secret(other, "jobcopilot-secrets", "old", False)

    def test_a_secret_owned_by_a_helm_release_is_not_taken_over(self) -> None:
        owned = (deploy.secret_data(valid_env()), {"app.kubernetes.io/managed-by": "Helm"})
        cluster = FakeCluster({"jc-secrets": owned})

        with self.assertRaises(deploy.DeployError):
            cluster.ensure_secret(valid_env(), "jc-secrets", None, False)

    def test_a_restart_owed_by_a_failed_deploy_is_still_done(self) -> None:
        data = deploy.secret_data(valid_env())
        cluster = FakeCluster({"s": (data, {}, {deploy.RESTART_PENDING: "true"})})

        self.assertTrue(cluster.ensure_secret(valid_env(), "s", None, False))

    def test_changing_an_installed_secret_records_the_owed_restart(self) -> None:
        cluster = FakeCluster({"s": (deploy.secret_data(valid_env()), {})})
        cluster.ensure_secret(valid_env(GEMINI_API_KEY="another-key"), "s", None, False)
        fresh = FakeCluster({})
        fresh.ensure_secret(valid_env(), "s", None, False)

        owed = [json.loads(c.applied[0])["metadata"]["annotations"] for c in (cluster, fresh)]
        self.assertEqual([deploy.RESTART_PENDING in a for a in owed], [True, False])

    def test_removing_an_optional_key_updates_the_secret(self) -> None:
        before = valid_env(SMTP_USERNAME="mailer")
        installed = json.loads(deploy.secret_manifest(before, "ns", "s"))
        cluster = FakeCluster({"s": (deploy.decode_secret(installed), {},
                                     installed["metadata"]["annotations"])})

        self.assertTrue(cluster.ensure_secret(valid_env(), "s", None, False))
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
