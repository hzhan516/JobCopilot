"""Static rendering checks for the three deployment paths (needs helm, kubectl, docker-compose)."""

import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import deploy  # noqa: E402
from test_deploy import valid_env  # noqa: E402

DEFAULT_PASSWORDS = re.compile(r"resume_pass|redis_pass|minioadmin|change-this-to|\bguest\b")
ALIAS_SOURCES = {
    "SPRING_DATASOURCE_USERNAME": "POSTGRES_USER",
    "SPRING_DATASOURCE_PASSWORD": "POSTGRES_PASSWORD",
    "SPRING_RABBITMQ_USERNAME": "RABBITMQ_USERNAME",
    "SPRING_RABBITMQ_PASSWORD": "RABBITMQ_PASSWORD",
    "RABBITMQ_DEFAULT_USER": "RABBITMQ_USERNAME",
    "RABBITMQ_DEFAULT_PASS": "RABBITMQ_PASSWORD",
}
CHART = deploy.K8S_DIR / "helm/jobcopilot"
PLAIN = deploy.K8S_DIR / "plain-yaml"


def output(command: list, **kwargs) -> subprocess.CompletedProcess:
    return subprocess.run(command, capture_output=True, text=True, **kwargs)


def helm(*args: str) -> subprocess.CompletedProcess:
    return output(["helm", "template", "jc", str(CHART), *args])


def helm_rendered() -> str:
    result = helm("--set", "secrets.existingSecret=jobcopilot-secrets",
                  "--set-file", f"postgres.initSql={deploy.DB_DIR / 'init.sql'}")
    assert result.returncode == 0, result.stderr
    return result.stdout


def kustomize_rendered(directory: Path) -> str:
    result = output(["kubectl", "kustomize", str(directory)])
    assert result.returncode == 0, result.stderr
    return result.stdout


class ClusterTemplatesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.rendered = {
            "helm": helm_rendered(),
            "yaml": kustomize_rendered(PLAIN / "overlays/development"),
        }

    def documents(self, path: str) -> list:
        return re.split(r"^---$", self.rendered[path], flags=re.M)

    def workload(self, path: str, component: str) -> str:
        for document in self.documents(path):
            if re.search(r"^kind: (Deployment|StatefulSet)$", document, re.M) and re.search(
                rf"^  name: \S*{component}$", document, re.M
            ):
                return document
        self.fail(f"{path}: no workload {component}")

    def test_no_secret_is_rendered_and_no_default_password_remains(self) -> None:
        for path, text in self.rendered.items():
            with self.subTest(path=path):
                self.assertNotRegex(text, r"(?m)^kind: Secret$")
                without_schema = "\n".join(
                    d for d in self.documents(path) if "postgres-init" not in d
                )
                self.assertNotRegex(without_schema, DEFAULT_PASSWORDS)

    def test_aliases_are_derived_from_canonical_secret_keys(self) -> None:
        components = {"SPRING_": "backend", "RABBITMQ_DEFAULT": "rabbitmq"}
        for path in self.rendered:
            for alias, source in ALIAS_SOURCES.items():
                component = next(v for k, v in components.items() if alias.startswith(k))
                with self.subTest(path=path, alias=alias):
                    self.assertRegex(
                        self.workload(path, component),
                        rf"name: {alias}\s+valueFrom:\s+secretKeyRef:\s+"
                        rf"(key: {source}\s+name: \S+|name: \S+\s+key: {source}\b)",
                    )

    def test_redis_authenticates_and_its_probes_require_pong(self) -> None:
        for path in self.rendered:
            with self.subTest(path=path):
                redis = self.workload(path, "redis")
                self.assertIn("--requirepass", redis)
                self.assertEqual(redis.count('redis-cli ping | grep -qx PONG'), 2)
                self.assertIn("REDISCLI_AUTH", redis)

    def test_the_database_name_and_user_come_from_the_secret(self) -> None:
        for path in self.rendered:
            with self.subTest(path=path):
                postgres = self.workload(path, "postgres")
                self.assertNotIn("resume_user", postgres)
                backend = self.workload(path, "backend")
                self.assertIn("5432/$(POSTGRES_DB)", backend)

    def test_ai_probes_separate_process_health_from_consumer_state(self) -> None:
        for path in self.rendered:
            with self.subTest(path=path):
                api = self.workload(path, "ai-service")
                self.assertRegex(api, r"startupProbe:\s*\n(\s+.*\n)*?\s+path: /health/live")
                worker = self.workload(path, "ai-worker")
                for probe, state in (("startupProbe", "live"), ("livenessProbe", "live"),
                                     ("readinessProbe", "ready")):
                    block = worker.split(f"{probe}:")[1].split("Probe:")[0]
                    self.assertIn("app.mq.supervisor", block)
                    self.assertIn(state, block)

    def test_pods_behind_a_service_keep_serving_while_their_endpoint_is_withdrawn(self) -> None:
        for path in self.rendered:
            for component in ("backend", "frontend", "ai-service"):
                with self.subTest(path=path, component=component):
                    workload = self.workload(path, component)
                    delay = re.search(r"preStop:\s+exec:\s+command:.*?sleep (\d+)", workload, re.S)
                    self.assertIsNotNone(delay, "no preStop delay")
                    grace = re.search(r"terminationGracePeriodSeconds: (\d+)", workload)
                    # The grace period includes the delay and must leave APIs 30s to finish requests.
                    drain = 1 if component == "frontend" else 30
                    self.assertGreaterEqual(int(grace[1]) if grace else 30, int(delay[1]) + drain)

    def test_backend_restarts_only_for_its_own_health(self) -> None:
        for path in self.rendered:
            with self.subTest(path=path):
                backend = self.workload(path, "backend")
                for probe, state in (("startupProbe", "liveness"), ("livenessProbe", "liveness"),
                                     ("readinessProbe", "readiness")):
                    block = backend.split(f"{probe}:")[1].split("Probe:")[0]
                    self.assertIn(f"/api/actuator/health/{state}", block)

    def test_application_pods_wait_for_their_dependencies_before_starting(self) -> None:
        needs = {
            "backend": ("postgres:5432", "rabbitmq:5672", "redis:6379"),
            "ai-service": ("rabbitmq:5672", "redis:6379", "minio:9000"),
            "ai-worker": ("rabbitmq:5672", "redis:6379", "minio:9000"),
        }
        for path in self.rendered:
            for component, dependencies in needs.items():
                workload = self.workload(path, component)
                for dependency in dependencies:
                    with self.subTest(path=path, component=component, dependency=dependency):
                        self.assertRegex(workload, r"name: wait-for-dependencies")
                        self.assertRegex(workload, rf"\b\S*{dependency}\b")

    def test_controller_traffic_needs_the_controller_namespace_and_pod_label(self) -> None:
        rendered = dict(self.rendered)
        rendered["yaml-production"] = kustomize_rendered(PLAIN / "overlays/production")
        for path, text in rendered.items():
            with self.subTest(path=path):
                self.assertNotRegex(text, r"(?m)^( *)- namespaceSelector: \{\}\n\1  podSelector")
                # k3s runs its bundled Traefik in kube-system.
                for namespace, controller in (("traefik", "traefik"), ("kube-system", "traefik"),
                                              ("ingress-nginx", "ingress-nginx")):
                    peers = re.findall(
                        rf"kubernetes\.io/metadata\.name: {namespace}\s*\n\s+podSelector:"
                        r"(.*?)ports:", text, re.S)
                    self.assertEqual(len(peers), 2, f"{controller}: frontend and backend")
                    for peer in peers:
                        self.assertIn(controller, peer)
                        self.assertNotIn("environment", peer)

    def test_the_production_overlay_keeps_the_names_its_configuration_refers_to(self) -> None:
        base = kustomize_rendered(PLAIN / "base")
        production = kustomize_rendered(PLAIN / "overlays/production")

        def names(text: str) -> set:
            return set(re.findall(r"^kind: (\S+)\nmetadata:(?:\n  [ ]+.*|\n  (?!name:).*)*"
                                  r"\n  name: (\S+)", text, re.M))

        self.assertEqual({n for n in names(base) if n[0] != "Namespace"},
                         {n for n in names(production) if n[0] != "Namespace"})
        services = {name for kind, name in names(production) if kind == "Service"}
        hosts = set(re.findall(r"(?:://|_HOST: )(jobcopilot-[a-z-]+)", production))
        self.assertTrue(hosts)
        self.assertLessEqual(hosts, services)


def documents_of(text: str) -> list:
    return re.split(r"^---$", text, flags=re.M)


def find_workload(text: str, component: str) -> str:
    for document in documents_of(text):
        if re.search(r"^kind: (Deployment|StatefulSet)$", document, re.M) and re.search(
            rf"^  name: \S*{component}$", document, re.M
        ):
            return document
    raise AssertionError(f"no workload {component}")


def policy(text: str, suffix: str) -> str:
    for document in documents_of(text):
        if "kind: NetworkPolicy" in document and re.search(rf"^  name: \S*{suffix}$", document, re.M):
            return document
    raise AssertionError(f"no network policy {suffix}")


def helm_values(*args: str) -> subprocess.CompletedProcess:
    return helm("--set", "secrets.existingSecret=jobcopilot-secrets", *args)


def spec_block(document: str, key: str) -> str:
    """One key of a policy spec; renderers order the keys differently."""
    return re.split(r"^  (?=[a-zA-Z])", document.split(f"\n  {key}:\n", 1)[1], flags=re.M)[0]


def env_entry(workload: str, name: str) -> str:
    """The text of one explicit env entry, which wins over every envFrom source."""
    found = re.search(rf"- name: {name}\n((?:\s+(?!- ).*\n)+)", workload)
    return found[1] if found else ""


PRODUCTION = ["-f", str(CHART / "values-production.yaml")]
AI_WORKLOADS = ("ai-service", "ai-worker")


class ModeTemplatesTest(unittest.TestCase):
    def test_helm_gives_every_process_the_same_explicit_mode(self) -> None:
        for mode in ("dev", "prod"):
            text = helm_values("--set", f"backend.springProfilesActive={mode}").stdout
            with self.subTest(mode=mode):
                backend = env_entry(find_workload(text, "backend"), "SPRING_PROFILES_ACTIVE")
                self.assertIn(mode, backend)
                for name in AI_WORKLOADS:
                    self.assertIn(mode, env_entry(find_workload(text, name), "ENV"))

    def test_plain_yaml_reads_the_mode_from_one_configmap_key(self) -> None:
        for overlay, mode in (("development", "dev"), ("production", "prod")):
            text = kustomize_rendered(PLAIN / "overlays" / overlay)
            with self.subTest(overlay=overlay):
                self.assertRegex(text, rf'SPRING_PROFILES_ACTIVE: "?{mode}"?\n')
                for component, name in (("backend", "SPRING_PROFILES_ACTIVE"),
                                        ("ai-service", "ENV"), ("ai-worker", "ENV")):
                    entry = env_entry(find_workload(text, component), name)
                    self.assertIn("configMapKeyRef", entry, component)
                    self.assertIn("key: SPRING_PROFILES_ACTIVE", entry, component)


class StorageTemplatesTest(unittest.TestCase):
    def rendered(self) -> dict:
        return {"helm": helm_rendered(), "yaml": kustomize_rendered(PLAIN / "overlays/production")}

    def test_clusters_store_uploads_in_minio_and_mount_no_temporary_upload_directory(self) -> None:
        for path, text in self.rendered().items():
            with self.subTest(path=path):
                backend = find_workload(text, "backend")
                self.assertTrue(env_entry(backend, "STORAGE_TYPE"), "Secret values could override it")
                self.assertRegex(text, r'STORAGE_TYPE: "?minio"?\n')
                self.assertNotIn("/app/uploads", backend)
                self.assertRegex(text, r'AI_ATTACHMENT_ALLOWED_HOSTS: "?\S*minio"?\n')

    def test_the_backend_may_reach_minio_and_nothing_else_new(self) -> None:
        for path, text in self.rendered().items():
            with self.subTest(path=path):
                egress = spec_block(policy(text, "backend-ingress"), "egress")
                rules = re.split(r"^  - ", egress, flags=re.M)
                self.assertTrue([r for r in rules if "component: minio" in r and "port: 9000" in r])
                ingress = spec_block(policy(text, "minio-ingress"), "ingress")
                self.assertIn("component: backend", ingress)
                self.assertNotIn("component: frontend", ingress)

    def test_storage_the_backend_cannot_keep_is_refused_by_the_chart(self) -> None:
        refused = {
            "s3 has no adapter": ["--set", "backend.storageType=s3"],
            "local has no shared volume": ["--set", "backend.storageType=local"],
            "temporary object store in production": [
                "--set", "backend.springProfilesActive=prod", "--set", "minio.persistence.type=emptyDir"],
        }
        for reason, args in refused.items():
            with self.subTest(reason=reason):
                result = helm_values(*args)
                self.assertNotEqual(result.returncode, 0)
                self.assertRegex(result.stderr, "storage|persist")

    def test_the_storage_type_is_readable_without_entering_a_pod(self) -> None:
        for path, text in self.rendered().items():
            with self.subTest(path=path):
                backend = find_workload(text, "backend")
                self.assertRegex(backend, r'name: STORAGE_TYPE\n\s+value: "?minio"?\n')

    def test_an_external_endpoint_needs_managed_mode_so_the_backend_can_reach_it(self) -> None:
        result = helm_values("--set", "aiService.minioEndpoint=https://store.example.test")

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("managed", result.stderr)

    def test_every_minio_data_mount_has_a_volume(self) -> None:
        for args in ([], ["-f", str(CHART / "values-minimal.yaml")],
                     ["--set", "global.rootlessMode=true"]):
            with self.subTest(args=args):
                minio = find_workload(helm_values(*args).stdout, "minio")
                self.assertRegex(minio, r"(volumeClaimTemplates:|volumes:)[\s\S]*name: data")


class ManagedBrokerTemplatesTest(unittest.TestCase):
    SETTINGS = [*PRODUCTION, "--set", "backend.managed.rabbitmqHost=mq.example.test",
                "--set", "backend.managed.rabbitmqPort=5680"]

    def test_java_and_python_get_the_same_address_and_non_default_port(self) -> None:
        text = helm_values(*self.SETTINGS).stdout
        for component, prefix in (("backend", "SPRING_RABBITMQ"), ("ai-service", "RABBITMQ"),
                                  ("ai-worker", "RABBITMQ")):
            with self.subTest(component=component):
                workload = find_workload(text, component)
                self.assertIn("mq.example.test", env_entry(workload, f"{prefix}_HOST"))
                self.assertIn("5680", env_entry(workload, f"{prefix}_PORT"))

    def test_only_the_clients_may_leave_for_the_broker_on_its_port(self) -> None:
        text = helm_values(*self.SETTINGS).stdout
        for suffix in ("backend-ingress", "ai-service-ingress", "ai-worker-egress"):
            with self.subTest(policy=suffix):
                self.assertRegex(policy(text, suffix), r"cidr: \S+\n\s+ports:\n\s+- protocol: TCP\n\s+port: 5680")
        self.assertNotIn("5680", policy(text, "frontend-ingress"))
        self.assertNotIn("0.0.0.0/0", text)

    def test_managed_mode_waits_for_no_in_chart_dependency(self) -> None:
        text = helm_values(*self.SETTINGS, "--set", "postgres.enabled=true",
                           "--set", "rabbitmq.enabled=true").stdout

        self.assertNotIn("wait-for-dependencies", text)

    def test_unsupported_or_open_ended_broker_settings_are_refused(self) -> None:
        refused = (
            ["--set", "backend.managed.rabbitmqHost=amqps://mq.example.test"],
            ["--set", "backend.managed.rabbitmqPort=5671"],
            ["--set", "backend.managed.rabbitmqHost="],
            ["--set", "networkPolicy.managed.rabbitmq.peers=null"],
            ["--set", "networkPolicy.managed.rabbitmq.peers[0].ipBlock.cidr=0.0.0.0/0"],
        )
        for override in refused:
            with self.subTest(override=override):
                result = helm_values(*self.SETTINGS, *override)
                self.assertNotEqual(result.returncode, 0, "rendered")
                self.assertRegex(result.stderr.lower(), "rabbitmq")


class ChartContractTest(unittest.TestCase):
    def test_a_chart_managed_secret_requires_every_credential(self) -> None:
        result = helm("--set", "secrets.adminEmail=a@example.test",
                      "--set", "secrets.adminPassword=long-enough-value")

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("secrets.", result.stderr)


class ComposeTest(unittest.TestCase):
    def config(self, *args: str) -> dict:
        with tempfile.TemporaryDirectory() as directory:
            namespace = deploy.build_parser().parse_args(
                ["validate", "--mode", "compose", "--env-file", "unused", *args]
            )
            command, process = deploy.compose_environment(
                namespace, valid_env(), Path(directory)
            )
            result = output(command + ["config", "--format", "json"], env=process)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def test_an_isolated_project_shares_no_names_images_or_credentials(self) -> None:
        config = self.config("--project", "isolated", "--image-tag", "abc123")

        services = config["services"]
        self.assertTrue(all(s["container_name"].startswith("isolated-") for s in services.values()))
        self.assertEqual(services["backend"]["image"], "localhost/jobcopilot-backend:abc123")
        self.assertNotIn("JWT_SECRET", services["ai-service"]["environment"])
        self.assertNotIn("ADMIN_PASSWORD", services["ai-worker"]["environment"])
        self.assertEqual(services["backend"]["environment"]["SPRING_DATASOURCE_USERNAME"], "jobs_user")

    def test_ai_healthchecks_follow_consumer_registration(self) -> None:
        compose = (Path(__file__).resolve().parent.parent / "docker-compose.yml").read_text()
        self.assertIn("http://localhost:8000/health/consumer", compose)
        self.assertIn('["CMD", "python", "-m", "app.mq.supervisor", "ready"]', compose)

    def test_the_default_project_keeps_its_names(self) -> None:
        services = self.config()["services"]

        self.assertEqual(services["ai-service"]["container_name"], "jobcopilot-ai")
        self.assertEqual(services["backend"]["image"], "jobcopilot-backend:latest")


class FrontendLogStreamTest(unittest.TestCase):
    def test_nginx_writes_only_warnings_and_errors_to_standard_error(self) -> None:
        dockerfile = (deploy.REPO / "frontend/Dockerfile").read_text()

        self.assertIn("error_log /dev/stderr warn;", dockerfile)
        self.assertIn("access_log /dev/stdout main;", dockerfile)


class FrontendProxyTest(unittest.TestCase):
    def test_backend_address_is_resolved_again_after_it_changes(self) -> None:
        frontend = deploy.REPO / "frontend"
        config = (frontend / "nginx.conf").read_text()

        # A literal upstream is resolved once at startup, so a restarted backend means 502.
        self.assertNotRegex(config, r"proxy_pass\s+http://backend")
        self.assertRegex(config, r"proxy_pass\s+\$backend_origin")
        self.assertIn("NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1", (frontend / "Dockerfile").read_text())
        self.assertIn("resolver ${NGINX_LOCAL_RESOLVERS}",
                      (frontend / "resolver.conf.template").read_text())


class ComposeColdStartTest(unittest.TestCase):
    def test_rabbitmq_health_command_cannot_create_a_root_owned_cookie(self) -> None:
        compose = (deploy.REPO / "docker-compose.yml").read_text()
        service = compose.split("\n  rabbitmq:\n", 1)[1].split("healthcheck:", 1)[1]

        # The first check runs before the server has written its Erlang cookie.
        self.assertIn('test: ["CMD", "su-exec", "rabbitmq", "rabbitmq-diagnostics"',
                      service.split("interval:", 1)[0])


if __name__ == "__main__":
    unittest.main()
