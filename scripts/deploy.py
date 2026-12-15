#!/usr/bin/env python3
"""Deploy JobCopilot with Compose, Helm or plain YAML from one private variable file.

The variable file is read as literal KEY=VALUE text and is never executed. Every command
validates it before touching any resource, and no output ever contains a value.
"""

import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import shlex
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Dict, List, NamedTuple, Optional, Set

REPO = Path(__file__).resolve().parent.parent
K8S_DIR = REPO / "docs/deployment/k8s"
DB_DIR = REPO / "backend/app/src/main/resources/db"
NAMESPACE_LABEL = "jobcopilot.io/managed-by"
NAMESPACE_OWNER = "deploy-py"
RESTART_PENDING = "jobcopilot.io/restart-pending"
MANAGED_KEYS = "jobcopilot.io/managed-keys"
CONFIG_SALT = "jobcopilot.io/config-salt"
CONFIG_DIGEST = "jobcopilot.io/config-digest"
DEFAULT_SECRET_NAME = "jobcopilot-secrets"
INIT_CONFIGMAP = "jobcopilot-postgres-init"

Env = Dict[str, str]

DEVELOPMENT_JWT_LIFETIME_MS = 86_400_000
AMQPS_PORT = 5671
# Only the backend adapters that exist: MinIO (or a compatible endpoint) and the local filesystem.
STORAGE_TYPES = ("", "local", "minio")
DEFAULT_UPLOAD_BUCKET = "resumes"
BROKER_URL_KEYS = ("SPRING_RABBITMQ_ADDRESSES", "RABBITMQ_URL", "AMQP_URL")
BROKER_VHOST_KEYS = ("SPRING_RABBITMQ_VIRTUAL_HOST", "RABBITMQ_VHOST", "RABBITMQ_DEFAULT_VHOST")
BROKER_ADDRESS_ALIASES = {"SPRING_RABBITMQ_HOST": "RABBITMQ_HOST", "SPRING_RABBITMQ_PORT": "RABBITMQ_PORT"}

CREDENTIAL_KEYS = (
    "ADMIN_EMAIL",
    "ADMIN_PASSWORD",
    "JWT_SECRET",
    "INTERNAL_API_KEY",
    "POSTGRES_DB",
    "POSTGRES_USER",
    "POSTGRES_PASSWORD",
    "RABBITMQ_USERNAME",
    "RABBITMQ_PASSWORD",
    "REDIS_PASSWORD",
    "MINIO_ACCESS_KEY",
    "MINIO_SECRET_KEY",
)
REQUIRED_KEYS = CREDENTIAL_KEYS + ("MINIO_MODEL_BUCKET", "LLM_TEXT_MODEL")
GENERATED_KEYS = (
    "ADMIN_PASSWORD",
    "JWT_SECRET",
    "INTERNAL_API_KEY",
    "POSTGRES_PASSWORD",
    "RABBITMQ_PASSWORD",
    "REDIS_PASSWORD",
    "MINIO_SECRET_KEY",
)
# Names some consumers expect for a canonical value. Templates derive them, so a file may
# omit them; a file that states a different value is ambiguous and refused.
ALIASES = {
    "SPRING_DATASOURCE_USERNAME": "POSTGRES_USER",
    "SPRING_DATASOURCE_PASSWORD": "POSTGRES_PASSWORD",
    "SPRING_RABBITMQ_USERNAME": "RABBITMQ_USERNAME",
    "SPRING_RABBITMQ_PASSWORD": "RABBITMQ_PASSWORD",
    "RABBITMQ_DEFAULT_USER": "RABBITMQ_USERNAME",
    "RABBITMQ_DEFAULT_PASS": "RABBITMQ_PASSWORD",
    "MINIO_ROOT_USER": "MINIO_ACCESS_KEY",
    "MINIO_ROOT_PASSWORD": "MINIO_SECRET_KEY",
}
# Former shipped defaults: accepting them would let a deployment look configured.
PUBLIC_VALUES = {
    "resume_pass",
    "redis_pass",
    "guest",
    "minioadmin",
    "minioadmin123",
    "changeme",
    "replace-with-your-api-key",
    "change-this-to-a-long-random-secret-at-least-32-characters",
}
MIN_LENGTHS = {"JWT_SECRET": 32, "ADMIN_PASSWORD": 8, "MINIO_SECRET_KEY": 8}
IDENTIFIER_KEYS = ("POSTGRES_DB", "POSTGRES_USER")
PROVIDER_KEYS = {
    "gemini": "GEMINI_API_KEY",
    "openai": "OPENAI_API_KEY",
    "anthropic": "ANTHROPIC_API_KEY",
    "vertex_ai": "VERTEX_CREDENTIALS",
}

BACKEND_PREFIXES = (
    "ADMIN_", "ALIYUN_OSS_", "APP_", "AWS_S3_", "CAPTCHA_", "EMAIL_", "FLYWAY_",
    "JWT_", "LOCAL_STORAGE_", "LOG_", "MANAGEMENT_", "OUTBOX_", "SEARCH_", "SMTP_",
    "SPRING_", "STORAGE_", "AI_CHAT_",
)
BACKEND_NAMES = (
    "ACCOUNT_PURGE_ENABLED", "INTERNAL_API_KEY", "LLM_EMBEDDING_MODEL", "LLM_EMBEDDING_MODEL_DIMENSION",
    "MINIO_ACCESS_KEY", "MINIO_SECRET_KEY", "MINIO_ENDPOINT", "MINIO_BUCKET_NAME",
    "MINIO_CONNECT_TIMEOUT", "MINIO_READ_TIMEOUT", "MINIO_WRITE_TIMEOUT",
    "REDIS_PASSWORD",
)
AI_PREFIXES = (
    "AI_", "BACKEND_", "CHAT_", "EMBEDDING_", "LLM_", "MINIO_PROBE_", "MQ_",
    "VERTEX_", "OPENAI_", "ANTHROPIC_", "GEMINI_", "OLLAMA_", "MIN_SAMPLES_",
    "RETRAIN_",
)
AI_NAMES = (
    "ENV", "INTERNAL_API_KEY", "LOG_LEVEL", "MINIO_ACCESS_KEY", "MINIO_SECRET_KEY",
    "MINIO_ENDPOINT", "MINIO_MODEL_BUCKET", "REDIS_PASSWORD",
)
# Compose-only settings and in-network addresses that the cluster templates set themselves.
CLUSTER_EXCLUDED_PREFIXES = ("COMPOSE_", "VITE_", "LOCAL_STORAGE_")
CLUSTER_EXCLUDED = set(ALIASES) | {
    "FRONTEND_HOST_PORT", "REDIS_HOST", "REDIS_PORT", "RABBITMQ_HOST", "RABBITMQ_PORT",
    "POSTGRES_HOST", "POSTGRES_PORT", "MINIO_ENDPOINT", "BACKEND_SERVICE_URL",
    "AI_SERVICE_BASE_URL", "VERTEX_CREDENTIALS", "FILE_STORAGE_PATH",
    "SPRING_PROFILES_ACTIVE", "SPRING_FLYWAY_ENABLED",
    # The templates own these; as Secret keys they would silently override the chosen mode.
    "ENV", "STORAGE_TYPE", "SPRING_RABBITMQ_HOST", "SPRING_RABBITMQ_PORT",
    # Derived by the templates from the storage endpoint; the Compose value would override it.
    "AI_ATTACHMENT_ALLOWED_HOSTS",
}

# Component name in the workload labels -> the chart values block that takes pod annotations.
COMPONENT_VALUES = {
    "backend": "backend", "ai-service": "aiService", "ai-worker": "aiWorker", "frontend": "frontend",
    "postgres": "postgres", "rabbitmq": "rabbitmq", "redis": "redis", "minio": "minio",
}
APPLICATION_COMPONENTS = ("backend", "ai-service", "ai-worker")
# The backend also receives these through explicit environment entries.
BACKEND_REFERENCES = ("POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD", "RABBITMQ_USERNAME",
                      "RABBITMQ_PASSWORD", "REDIS_HOST", "REDIS_PORT")
AI_REFERENCES = ("RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_USERNAME", "RABBITMQ_PASSWORD",
                 "REDIS_HOST", "REDIS_PORT", "SPRING_PROFILES_ACTIVE")
DATASTORE_KEYS = {
    "postgres": ("POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD"),
    "rabbitmq": ("RABBITMQ_USERNAME", "RABBITMQ_PASSWORD"),
    "redis": ("REDIS_PASSWORD",),
    "minio": ("MINIO_ACCESS_KEY", "MINIO_SECRET_KEY"),
}
FRONTEND_PREFIX = "nginx/"


class DeployError(Exception):
    """A refusal that is safe to print: it names keys and resources, never values."""


# ─── Variable file ───


def read_env(path: Path) -> Env:
    env: Env = {}
    for number, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        key = key.strip()
        if not separator or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key):
            raise DeployError(f"{path.name} line {number} is not KEY=VALUE")
        if key in env:
            raise DeployError(f"{path.name} defines {key} twice")
        value = value.strip()
        if len(value) > 1 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        env[key] = value
    return env


def upgrade_problems(env: Env) -> List[str]:
    """Settings the backend refuses because they would skip or falsify the database upgrade."""
    problems = [
        f"remove {key}: existing databases are now recognized from their schema"
        for key in ("FLYWAY_BASELINE_ON_MIGRATE", "SPRING_FLYWAY_BASELINE_ON_MIGRATE")
        if env.get(key, "").lower() == "true"
    ]
    problems += [
        f"remove {key}: a forced baseline skips required database migrations"
        for key in ("FLYWAY_BASELINE_VERSION", "SPRING_FLYWAY_BASELINE_VERSION")
        if env.get(key)
    ]
    problems += [
        f"remove {key}: the upgrade always applies every migration to the public schema"
        for key in ("SPRING_FLYWAY_TARGET", "SPRING_FLYWAY_TABLE", "SPRING_FLYWAY_SCHEMAS",
                    "SPRING_FLYWAY_DEFAULT_SCHEMA", "SPRING_FLYWAY_LOCATIONS")
        if env.get(key)
    ]
    if is_production(env.get("SPRING_PROFILES_ACTIVE", "")) and env.get("SPRING_FLYWAY_ENABLED", "").lower() == "false":
        problems.append("remove SPRING_FLYWAY_ENABLED=false: the prod profile must upgrade the database")
    return problems


def is_production(profiles: str) -> bool:
    return "prod" in [profile.strip() for profile in profiles.split(",")]


def mode_problems(env: Env) -> List[str]:
    """SPRING_PROFILES_ACTIVE is the only mode switch; the templates derive the AI service ENV from it."""
    production = is_production(env.get("SPRING_PROFILES_ACTIVE", ""))
    problems = []
    if env.get("ENV") and (env["ENV"] == "dev") == production:
        problems.append("ENV contradicts SPRING_PROFILES_ACTIVE; remove ENV, the AI service follows the profile")
    lifetime = env.get("JWT_ACCESS_EXPIRATION", "")
    if production and lifetime.isdigit() and int(lifetime) >= DEVELOPMENT_JWT_LIFETIME_MS:
        problems.append("remove JWT_ACCESS_EXPIRATION: it holds the development token lifetime")
    return problems


def broker_address_problems(key: str, value: str) -> List[str]:
    if key.endswith("HOST"):
        if re.search(r"[\s:/@]", value):
            return [f"{key} must be a bare host name; TLS and broker URLs are not supported"]
    elif not (value.isdigit() and 0 < int(value) < 65536 and int(value) != AMQPS_PORT):
        return [f"{key} must be a plain AMQP port; amqps is not supported"]
    return []


def broker_problems(env: Env) -> List[str]:
    """Settings the clients would ignore or downgrade: only plain AMQP on the default vhost works."""
    problems = [f"remove {key}: set RABBITMQ_HOST and RABBITMQ_PORT instead"
                for key in BROKER_URL_KEYS if env.get(key)]
    problems += [f"remove {key}: only the default RabbitMQ virtual host is supported"
                 for key in BROKER_VHOST_KEYS if env.get(key, "") not in ("", "/")]
    if env.get("SPRING_RABBITMQ_SSL_ENABLED", "").lower() == "true":
        problems.append("remove SPRING_RABBITMQ_SSL_ENABLED: TLS to RabbitMQ is not supported")
    for key in (*BROKER_ADDRESS_ALIASES, *BROKER_ADDRESS_ALIASES.values()):
        if env.get(key):
            problems += broker_address_problems(key, env[key])
    problems += [f"{alias} conflicts with {source}; keep {source} only"
                 for alias, source in BROKER_ADDRESS_ALIASES.items()
                 if env.get(alias) and env.get(source) and env[alias] != env[source]]
    return problems


def storage_problems(env: Env) -> List[str]:
    problems = []
    if env.get("STORAGE_TYPE", "").lower() not in STORAGE_TYPES:
        problems.append("STORAGE_TYPE must be minio or local; there is no s3 or oss adapter")
    if env.get("MINIO_MODEL_BUCKET") == env.get("MINIO_BUCKET_NAME", DEFAULT_UPLOAD_BUCKET):
        problems.append("MINIO_BUCKET_NAME must differ from MINIO_MODEL_BUCKET")
    return problems


def validate(env: Env) -> List[str]:
    problems = [f"{key} is required" for key in REQUIRED_KEYS if not env.get(key)]
    problems += [
        f"{key} still holds a published default value"
        for key in CREDENTIAL_KEYS
        if key.endswith(("PASSWORD", "SECRET", "SECRET_KEY")) and env.get(key) in PUBLIC_VALUES
    ]
    problems += [
        f"{alias} conflicts with {source}; keep {source} only"
        for alias, source in ALIASES.items()
        if alias in env and env[alias] != env.get(source)
    ]
    problems += [
        f"{key} needs at least {length} characters"
        for key, length in MIN_LENGTHS.items()
        if env.get(key) and len(env[key]) < length
    ]
    problems += [
        f"{key} may only contain letters, digits and underscores"
        for key in IDENTIFIER_KEYS
        if env.get(key) and not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", env[key])
    ]
    provider = env.get("LLM_TEXT_MODEL", "").partition("/")[0]
    provider_key = PROVIDER_KEYS.get(provider)
    if provider_key and env.get(provider_key, "") in PUBLIC_VALUES | {""}:
        problems.append(f"{provider_key} is required for LLM_TEXT_MODEL provider {provider}")
    problems += mode_problems(env) + broker_problems(env) + storage_problems(env)
    return problems + upgrade_problems(env)


def rendered_settings(manifest: str) -> Env:
    """The scalar entries of the rendered application ConfigMap."""
    settings: Env = {}
    for document in re.split(r"^---$", manifest, flags=re.M):
        if re.search(r"^kind: ConfigMap$", document, re.M) and re.search(r"^  name: \S+-config$", document, re.M):
            settings.update((key, value.strip("\"'")) for key, value in
                            re.findall(r"^  ([A-Z][A-Z0-9_]*): (.*)$", document, re.M))
    return settings


def cluster_mode(env: Env, rendered: Env) -> str:
    """The profile the cluster will run; refuses a private file that the templates would contradict."""
    problems = []
    if env.get("STORAGE_TYPE", "").lower() not in ("", "minio"):
        problems.append("remove STORAGE_TYPE: clusters keep uploads in MinIO, there is no shared volume")
    stated = env.get("SPRING_PROFILES_ACTIVE", "")
    default = rendered.get("SPRING_PROFILES_ACTIVE", "dev")
    if stated and stated != default and default != "dev":
        problems.append("SPRING_PROFILES_ACTIVE contradicts the Helm values")
    mode = stated or default
    problems += mode_problems({**env, "SPRING_PROFILES_ACTIVE": mode})
    # The Compose service name and port are the example file's defaults, not a choice for a cluster.
    for keys, default_value, setting in (
        (("RABBITMQ_HOST", "SPRING_RABBITMQ_HOST"), "rabbitmq", "RABBITMQ_HOST"),
        (("RABBITMQ_PORT", "SPRING_RABBITMQ_PORT"), "5672", "RABBITMQ_PORT"),
    ):
        for key in keys:
            if env.get(key) not in (None, "", default_value, rendered.get(setting)):
                problems.append(f"{key} is not what the templates use; set backend.managed in Helm "
                                "values or remove it")
    if problems:
        raise DeployError("Conflicting configuration:\n  " + "\n  ".join(problems))
    return mode


def check_downgrade(env: Env, mode: str, live: Env) -> None:
    """Dev mode turns internal authentication off, so leaving production has to be said aloud."""
    if not env.get("SPRING_PROFILES_ACTIVE") and "prod" not in mode \
            and "prod" in live.get("SPRING_PROFILES_ACTIVE", ""):
        raise DeployError("The running installation is in production mode and this deploy would leave it; "
                          "set SPRING_PROFILES_ACTIVE=prod, or dev if that is intended")


def init_env(target: Path, admin_email: str, template: Path) -> None:
    lines = []
    for line in template.read_text(encoding="utf-8").splitlines():
        key = line.partition("=")[0]
        if "=" not in line or line.startswith("#"):
            lines.append(line)
        elif key in GENERATED_KEYS:
            lines.append(f"{key}={secrets.token_urlsafe(32)}")
        elif key == "ADMIN_EMAIL":
            lines.append(f"{key}={admin_email}")
        else:
            lines.append(line)
    try:
        descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        raise DeployError(f"{target} already exists; its credentials are kept") from None
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")


# ─── Derived data ───


def service_env(service: str, env: Env) -> Env:
    prefixes, names = {
        "backend": (BACKEND_PREFIXES, BACKEND_NAMES),
        "ai": (AI_PREFIXES, AI_NAMES),
    }[service]
    return {
        key: value
        for key, value in env.items()
        if key in names or key.startswith(prefixes)
    }


def write_compose_env(path: Path, env: Env) -> None:
    """Write values so that Compose neither interpolates nor re-splits them."""
    unquotable = [key for key, value in env.items() if "'" in value or "\n" in value]
    if unquotable:
        raise DeployError(f"Compose cannot quote a single quote in: {', '.join(unquotable)}")
    text = "".join(f"{key}='{value}'\n" for key, value in env.items())
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        handle.write(text)


def secret_data(env: Env) -> Env:
    return {
        key: value
        for key, value in env.items()
        if value
        and key not in CLUSTER_EXCLUDED
        and not key.startswith(CLUSTER_EXCLUDED_PREFIXES)
    }


def secret_manifest(env: Env, namespace: str, name: str,
                    annotations: Optional[Env] = None) -> str:
    data = secret_data(env)
    return json.dumps(
        {
            "apiVersion": "v1",
            "kind": "Secret",
            "type": "Opaque",
            "metadata": {"name": name, "namespace": namespace,
                         "annotations": {MANAGED_KEYS: ",".join(sorted(data)), **(annotations or {})}},
            # Not stringData: server-side apply could not prune a key removed from the file.
            "data": {key: base64.b64encode(value.encode()).decode() for key, value in data.items()},
        }
    )


def as_secret(data: Env, labels: Env, annotations: Optional[Env] = None) -> dict:
    """The shape `kubectl get secret -o json` returns."""
    encoded = {key: base64.b64encode(value.encode()).decode() for key, value in data.items()}
    return {"data": encoded, "metadata": {"labels": labels, "annotations": annotations or {}}}


def decode_secret(found: dict) -> Env:
    return {
        key: base64.b64decode(value).decode()
        for key, value in found.get("data", {}).items()
    }


def check_existing_secret(current: Env, wanted: Env) -> None:
    # An empty value means the store ran without that credential, so adding one is safe.
    changed = [key for key in CREDENTIAL_KEYS if current.get(key) and current[key] != wanted.get(key)]
    if changed:
        raise DeployError(
            "The existing Secret holds different credentials for: "
            f"{', '.join(changed)}. Copy the deployed values into the variable file; "
            "rotating them needs the data stores to be updated first."
        )


# ─── Restarting only what a change affects ───


class Workload(NamedTuple):
    kind: str
    name: str
    component: str
    stamp: Optional[str]


def consumes(component: str, key: str) -> bool:
    if component == "backend":
        return key in BACKEND_NAMES + BACKEND_REFERENCES or key.startswith(BACKEND_PREFIXES)
    if component in APPLICATION_COMPONENTS:
        return key in AI_NAMES + AI_REFERENCES or key.startswith(AI_PREFIXES)
    if component == "frontend":
        return key.startswith(FRONTEND_PREFIX)
    return key in DATASTORE_KEYS.get(component, ())


def config_digest(salt: str, component: str, values: Dict[str, Env]) -> str:
    consumed = [(source, key, value) for source, entries in values.items()
                for key, value in entries.items() if consumes(component, key)]
    message = json.dumps(sorted(consumed)).encode()
    return hmac.new(salt.encode(), message, hashlib.sha256).hexdigest()[:32]


def restart_stamps(workloads: List[Workload], salt: str, live: Dict[str, Env], desired: Dict[str, Env],
                   pending: Set[str]) -> Dict[str, str]:
    """Pod annotations per component. A new value rolls that component's pods exactly once.

    A component is stamped when what it reads changes or a restart is still owed. Once stamped it
    keeps the annotation, because dropping it would roll the pods again.
    """
    stamps = {}
    for workload in workloads:
        component = workload.component
        wanted = config_digest(salt, component, desired)
        if (config_digest(salt, component, live) != wanted or component in pending
                or workload.stamp is not None):
            stamps[component] = wanted
    return stamps


def pending_restarts(annotations: Env) -> Set[str]:
    recorded = annotations.get(RESTART_PENDING, "")
    if recorded == "true":
        # Written by the previous release of this tool, which restarted everything.
        return set(APPLICATION_COMPONENTS)
    return set(filter(None, recorded.split(",")))


# ─── Commands against the targets ───


def run(command: List[str], *, stdin: Optional[str] = None, capture: bool = False,
        env: Optional[Env] = None) -> str:
    result = subprocess.run(
        command, input=stdin, text=True, env=env,
        stdout=subprocess.PIPE if capture else None,
        stderr=subprocess.PIPE if capture else None,
    )
    if result.returncode != 0:
        detail = (result.stderr or "").strip().splitlines()
        raise DeployError(f"{command[0]} failed: {detail[-1] if detail else 'see output above'}")
    return result.stdout or ""


class Cluster:
    def __init__(self, kubectl: str, namespace: str) -> None:
        self.base = shlex.split(kubectl)
        self.namespace = namespace

    def kubectl(self, *args: str, stdin: Optional[str] = None, capture: bool = True) -> str:
        return run(self.base + list(args), stdin=stdin, capture=capture)

    def find(self, *args: str) -> Optional[dict]:
        output = self.kubectl("get", *args, "--ignore-not-found", "-o", "json")
        return json.loads(output) if output.strip() else None

    def ensure_namespace(self, adopt: bool) -> None:
        found = self.find("namespace", self.namespace)
        if found is None:
            self.kubectl("create", "namespace", self.namespace)
        elif found["metadata"].get("labels", {}).get(NAMESPACE_LABEL) != NAMESPACE_OWNER and not adopt:
            raise DeployError(
                f"Namespace {self.namespace} exists and was not created by this tool; "
                "pass --adopt-namespace only if it belongs to this installation"
            )
        self.kubectl("label", "namespace", self.namespace,
                     f"{NAMESPACE_LABEL}={NAMESPACE_OWNER}", "--overwrite")

    def apply(self, manifest: str) -> None:
        # Server-side apply keeps no last-applied annotation, which would copy Secret values.
        self.kubectl("apply", "--server-side", "--force-conflicts", "-f", "-", stdin=manifest)

    def apply_workloads(self, manifest: str) -> None:
        """Apply manifests that hold no Secret, including over a plain `kubectl apply` installation."""
        listed = self.kubectl("get", "statefulset,deployment", "-n", self.namespace,
                              "--show-managed-fields", "-o", "json")
        managers = {entry.get("manager")
                    for item in json.loads(listed or "{}").get("items", [])
                    for entry in item["metadata"].get("managedFields", [])}
        if "kubectl-client-side-apply" in managers:
            # Server-side apply cannot drop fields that manager still owns; a client-side merge can.
            self.kubectl("apply", "-f", "-", stdin=manifest)
        self.apply(manifest)

    def check_secret(self, env: Env, name: str, previous: Optional[str],
                     rotated: bool) -> "tuple[Optional[dict], Env]":
        """Refuse an unsafe Secret change; return the Secret and the values the pods run with."""
        found = self.find("secret", name, "-n", self.namespace)
        if found and found["metadata"].get("labels", {}).get("app.kubernetes.io/managed-by") == "Helm":
            raise DeployError(
                f"Secret {name} belongs to a Helm release, which would delete it; choose "
                "another --secret-name and pass this one as --previous-secret"
            )
        baseline = found
        if found is None and previous:
            baseline = self.find("secret", previous, "-n", self.namespace)
            if baseline is None:
                raise DeployError(f"Secret {previous} does not exist in {self.namespace}")
        if baseline is None and not rotated:
            if self.kubectl("get", "pvc", "-n", self.namespace, "-o", "name").strip():
                raise DeployError(
                    f"{self.namespace} already has data volumes but no Secret {name}; "
                    "pass --previous-secret with the Secret they were created with"
                )
        current = decode_secret(baseline) if baseline else {}
        if not rotated:
            check_existing_secret(current, secret_data(env))
        return found, current

    def write_secret(self, env: Env, name: str, found: Optional[dict], current: Env, salt: str,
                     owed: Set[str]) -> None:
        """Store the values and, before any workload changes, which restarts they still owe."""
        wanted = secret_data(env)
        annotations = (found or {}).get("metadata", {}).get("annotations") or {}
        removed = set(filter(None, annotations.get(MANAGED_KEYS, "").split(","))) - set(wanted)
        unchanged = (found and not removed and annotations.get(CONFIG_SALT) == salt
                     and owed == pending_restarts(annotations)
                     and all(current.get(key) == value for key, value in wanted.items()))
        if unchanged:
            return
        record = {CONFIG_SALT: salt}
        if owed:
            record[RESTART_PENDING] = ",".join(sorted(owed))
        self.apply(secret_manifest(env, self.namespace, name, record))

    def workloads(self, selector: str) -> List[Workload]:
        listed = self.find("statefulset,deployment", "-n", self.namespace, "-l", selector)
        return [
            Workload(item["kind"], item["metadata"]["name"],
                     item["metadata"].get("labels", {}).get("app.kubernetes.io/component", ""),
                     (item["spec"]["template"]["metadata"].get("annotations") or {}).get(CONFIG_DIGEST))
            for item in (listed or {}).get("items", [])
        ]

    def live_config(self, workloads: List[Workload]) -> Env:
        """What the running installation reads now, from the ConfigMaps its workloads belong to."""
        if not workloads:
            return {}
        listed = self.find("configmap", "-n", self.namespace)
        names = {w.name[: -len(w.component) - 1] for w in workloads if w.component}
        return config_entries([item for item in (listed or {}).get("items", [])
                               if any(item["metadata"]["name"].startswith(f"{n}-") or
                                      item["metadata"]["name"] == "nginx-config" for n in names)])

    def config_values(self, manifest: str) -> Env:
        """The data of the ConfigMaps in a manifest, converted by kubectl exactly as the cluster stores it."""
        documents = [d for d in re.split(r"^---$", manifest, flags=re.M)
                     if re.search(r"^kind: ConfigMap$", d, re.M)]
        output = self.kubectl("create", "--dry-run=client", "-f", "-", "-o", "json",
                              stdin="\n---\n".join(documents))
        return config_entries(parse_json_stream(output))


def parse_json_stream(text: str) -> List[dict]:
    decoder, items, position = json.JSONDecoder(), [], 0
    while position < len(text.rstrip()):
        item, position = decoder.raw_decode(text, position)
        items += item.get("items", []) if item.get("kind") == "List" else [item]
        position += len(text[position:]) - len(text[position:].lstrip())
    return items


def config_entries(configmaps: List[dict]) -> Env:
    """Application settings by name; the Nginx files are kept apart under their own prefix."""
    entries: Env = {}
    for item in configmaps:
        name = item["metadata"]["name"]
        if name.endswith("-config"):
            entries.update(item.get("data", {}))
        elif "nginx" in name:
            entries.update({FRONTEND_PREFIX + key: value for key, value in item.get("data", {}).items()})
    return entries


def image_overrides(args: argparse.Namespace) -> Dict[str, str]:
    return {
        service: f"{args.image_prefix}jobcopilot-{service}"
        for service in ("backend", "ai-service", "frontend")
    }


def helm_command(args: argparse.Namespace, verb: List[str], secret_name: str, mode: str = "",
                 stamps: Optional[Env] = None) -> List[str]:
    images = image_overrides(args)
    settings = {
        "namespace.create": "false",
        "namespace.name": args.namespace,
        "secrets.existingSecret": secret_name,
        "backend.image.repository": images["backend"],
        "backend.image.tag": args.image_tag,
        "aiService.image.repository": images["ai-service"],
        "aiService.image.tag": args.image_tag,
        "aiWorker.image.repository": images["ai-service"],
        "aiWorker.image.tag": args.image_tag,
        "frontend.image.repository": images["frontend"],
        "frontend.image.tag": args.image_tag,
        "ingress.host": args.host,
    }
    if mode:
        settings["backend.springProfilesActive"] = mode.replace(",", "\\,")
    if args.pause_traffic:
        settings["ingress.enabled"] = "false"
    annotation = CONFIG_DIGEST.replace(".", "\\.")
    for component, stamp in (stamps or {}).items():
        settings[f"{COMPONENT_VALUES[component]}.podAnnotations.{annotation}"] = stamp
    command = shlex.split(args.helm) + verb + [
        args.release, str(K8S_DIR / "helm/jobcopilot"), "-n", args.namespace,
        "--set-file", f"postgres.initSql={DB_DIR / 'init.sql'}",
    ]
    for values in args.values:
        command += ["-f", values]
    for key, value in settings.items():
        literal = key.endswith("tag") or "podAnnotations" in key
        command += ["--set-string" if literal else "--set", f"{key}={value}"]
    return command


def targeted(patch: dict) -> dict:
    """Match by kind and name: the base resources still carry their own namespace here."""
    return {"target": {"kind": patch["kind"], "name": patch["metadata"]["name"]}, "patch": json.dumps(patch)}


def overlay_patches(args: argparse.Namespace, mode: str, workloads: List[Workload],
                    stamps: Env) -> List[dict]:
    if args.pause_traffic:
        ingress = {"apiVersion": "networking.k8s.io/v1", "kind": "Ingress",
                   "metadata": {"name": "jobcopilot"}, "$patch": "delete"}
        patches = [targeted(ingress)]
    else:
        host = json.dumps([{"op": "replace", "path": "/spec/rules/0/host", "value": args.host}])
        patches = [{"target": {"kind": "Ingress", "name": "jobcopilot"}, "patch": host}]
    if mode:
        config = {"apiVersion": "v1", "kind": "ConfigMap", "metadata": {"name": "jobcopilot-config"},
                  "data": {"SPRING_PROFILES_ACTIVE": mode}}
        patches.append(targeted(config))
    for workload in workloads:
        if workload.component in stamps:
            annotations = {CONFIG_DIGEST: stamps[workload.component]}
            stamped = {"apiVersion": "apps/v1", "kind": workload.kind, "metadata": {"name": workload.name},
                       "spec": {"template": {"metadata": {"annotations": annotations}}}}
            patches.append(targeted(stamped))
    return patches


def write_overlay(args: argparse.Namespace, directory: Path, patches: List[dict]) -> Path:
    shutil.copytree(K8S_DIR / "plain-yaml/base", directory / "base")
    overlay = directory / "overlay"
    overlay.mkdir()
    kustomization = {
        "apiVersion": "kustomize.config.k8s.io/v1beta1",
        "kind": "Kustomization",
        "namespace": args.namespace,
        "resources": ["../base"],
        "images": [
            {"name": f"jobcopilot-{service}", "newName": image, "newTag": args.image_tag}
            for service, image in image_overrides(args).items()
        ],
        "patches": patches,
    }
    # JSON is valid YAML, so no YAML library is needed.
    (overlay / "kustomization.yaml").write_text(json.dumps(kustomization, indent=2))
    return overlay


def render_overlay(args: argparse.Namespace, mode: str = "", workloads: Optional[List[Workload]] = None,
                   stamps: Optional[Env] = None) -> str:
    with tempfile.TemporaryDirectory() as directory:
        patches = overlay_patches(args, mode, workloads or [], stamps or {})
        overlay = write_overlay(args, Path(directory), patches)
        return run(shlex.split(args.kubectl) + ["kustomize", str(overlay)], capture=True)


def render_desired(args: argparse.Namespace, cluster: Cluster, mode: str) -> Env:
    if args.mode == "helm":
        manifest = run(helm_command(args, ["template"], args.secret_name, mode), capture=True)
    else:
        manifest = render_overlay(args, mode)
    return cluster.config_values(manifest)


def workload_selector(args: argparse.Namespace) -> str:
    """Only this installation's workloads, never every one in the namespace."""
    if args.mode == "helm":
        return f"app.kubernetes.io/instance={args.release}"
    return "app.kubernetes.io/name=jobcopilot,app.kubernetes.io/managed-by=kustomize"


def apply_release(args: argparse.Namespace, cluster: Cluster, mode: str, workloads: List[Workload],
                  stamps: Env) -> None:
    if args.mode == "helm":
        command = helm_command(args, ["upgrade", "--install"], args.secret_name, mode, stamps)
        run(command + ["--wait", "--timeout", args.timeout])
        return
    config = cluster.kubectl(
        "create", "configmap", INIT_CONFIGMAP, "-n", args.namespace,
        f"--from-file={DB_DIR / 'init-db.sh'}", f"--from-file={DB_DIR / 'init.sql'}",
        "--dry-run=client", "-o", "json",
    )
    cluster.apply(config)
    cluster.apply_workloads(render_overlay(args, mode, workloads, stamps))
    if args.pause_traffic:
        # Apply prunes nothing, so an ingress from an earlier run has to be removed by name.
        cluster.kubectl("delete", "ingress", "jobcopilot", "-n", args.namespace, "--ignore-not-found")


def wait_for_release(args: argparse.Namespace, cluster: Cluster, stamps: Env) -> None:
    applied = cluster.workloads(workload_selector(args))
    for workload in applied:
        cluster.kubectl("rollout", "status", f"{workload.kind.lower()}/{workload.name}", "-n",
                        args.namespace, f"--timeout={args.timeout}", capture=False)
    stale = [w.name for w in applied if w.component in stamps and w.stamp != stamps[w.component]]
    if stale:
        raise DeployError(f"The new configuration did not reach: {', '.join(stale)}; run again")


def deploy_cluster(args: argparse.Namespace, env: Env, mode: str) -> None:
    import upload_migration  # deferred: that module builds on this one

    cluster = Cluster(args.kubectl, args.namespace)
    name = args.secret_name
    config = render_desired(args, cluster, mode)
    pods = upload_migration.ClusterPods(cluster, args.release if args.mode == "helm" else "")
    target = {"endpoint": config.get("MINIO_ENDPOINT", ""),
              "bucket": env.get("MINIO_BUCKET_NAME") or DEFAULT_UPLOAD_BUCKET}
    # Before the namespace, Secret or any manifest: replacing a pod can destroy its uploads.
    upload_migration.guard(pods, target)
    workloads = cluster.workloads(workload_selector(args))
    live_config = cluster.live_config(workloads)
    check_downgrade(env, mode, live_config)
    cluster.ensure_namespace(args.adopt_namespace)
    found, current = cluster.check_secret(env, name, args.previous_secret, args.credentials_rotated)

    annotations = (found or {}).get("metadata", {}).get("annotations") or {}
    salt = annotations.get(CONFIG_SALT) or secrets.token_hex(16)
    live = {"secret": current, "config": live_config}
    desired = {"secret": secret_data(env), "config": config}
    stamps = restart_stamps(workloads, salt, live, desired, pending_restarts(annotations))
    owed = {w.component for w in workloads
            if w.component in stamps and stamps[w.component] != w.stamp}
    cluster.write_secret(env, name, found, current, salt, owed)

    upload_migration.guard(pods, target)
    apply_release(args, cluster, mode, workloads, stamps)
    wait_for_release(args, cluster, stamps)
    if owed:
        cluster.kubectl("annotate", "secret", name, "-n", args.namespace, f"{RESTART_PENDING}-")


def compose_binary() -> List[str]:
    return ["docker-compose"] if shutil.which("docker-compose") else ["docker", "compose"]


def compose_environment(args: argparse.Namespace, env: Env, directory: Path) -> "tuple[List[str], Env]":
    """Write the per-service files and return the Compose command with its process environment."""
    write_compose_env(directory / "compose.env", env)
    for service in ("backend", "ai"):
        write_compose_env(directory / f"{service}.env", service_env(service, env))
    # The shell would otherwise override the selected file.
    process = {key: value for key, value in os.environ.items() if key not in env}
    process.update(
        JOBCOPILOT_BACKEND_ENV_FILE=str(directory / "backend.env"),
        JOBCOPILOT_AI_ENV_FILE=str(directory / "ai.env"),
        COMPOSE_CONTAINER_PREFIX=args.project,
        COMPOSE_IMAGE_PREFIX=args.image_prefix if args.image_tag else "",
        COMPOSE_IMAGE_TAG=args.image_tag or "latest",
    )
    binary = compose_binary()
    command = binary + ["-p", args.project, "-f", str(REPO / "docker-compose.yml"),
                        "--env-file", str(directory / "compose.env")]
    for extra in args.values:
        command += ["-f", extra]
    return command, process


def check_compose_ownership(project: str) -> None:
    label = "com.docker.compose.project"
    listing = run(
        ["docker", "ps", "-a", "--filter", f"label={label}={project}",
         "--format", f'{{{{.Label "{label}.working_dir"}}}}'],
        capture=True,
    )
    foreign = {line for line in listing.splitlines() if line and Path(line).resolve() != REPO}
    if foreign:
        raise DeployError(f"Compose project {project} already runs from another directory")


def check_compose_credentials(previous: Path, has_volumes: bool, env: Env, rotated: bool) -> None:
    """PostgreSQL and RabbitMQ keep the credentials their volumes were created with."""
    if rotated or not has_volumes:
        return
    if not previous.is_file():
        raise DeployError(
            f"This project already has data volumes but {previous} does not record their "
            "credentials; put the deployed values in the variable file and pass "
            "--credentials-rotated"
        )
    check_existing_secret(read_env(previous), env)


def compose_has_volumes(project: str) -> bool:
    listing = run(
        ["docker", "volume", "ls", "-q", "--filter", f"label=com.docker.compose.project={project}"],
        capture=True,
    )
    return bool(listing.strip())


def deploy_compose(args: argparse.Namespace, env: Env) -> None:
    check_compose_ownership(args.project)
    # Per project: another project's deploy must not vouch for this one's volumes.
    directory = Path(f"{args.env_file}.d") / args.project
    check_compose_credentials(directory / "compose.env", compose_has_volumes(args.project),
                              env, args.credentials_rotated)
    directory.parent.mkdir(mode=0o700, exist_ok=True)
    directory.mkdir(mode=0o700, exist_ok=True)
    command, process = compose_environment(args, env, directory)
    run(command + ["up", "-d", "--wait"] + (["--build"] if args.build else []), env=process)
    print(f"Stop with: {shlex.join(command)} down")


def check_rendering(args: argparse.Namespace, env: Env) -> str:
    """Render the chosen templates without contacting or changing any target.

    For a cluster, also return the profile it will run with.
    """
    if args.mode == "compose":
        with tempfile.TemporaryDirectory() as directory:
            command, process = compose_environment(args, env, Path(directory))
            run(command + ["config", "--quiet"], env=process, capture=True)
        return ""
    if args.mode == "helm":
        rendered = run(helm_command(args, ["template"], args.secret_name), capture=True)
    else:
        rendered = render_overlay(args)
    mode = cluster_mode(env, rendered_settings(rendered))
    # Render again as it will be applied: the chart refuses some combinations only in production.
    if args.mode == "helm":
        run(helm_command(args, ["template"], args.secret_name, mode), capture=True)
    return mode


# ─── Command line ───


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)

    init = commands.add_parser("init", help="create a variable file with new internal credentials")
    init.add_argument("--env-file", required=True, type=Path)
    init.add_argument("--admin-email", required=True)

    for name, text in (("validate", "check the file and render, changing nothing"),
                       ("up", "install or upgrade"),
                       ("secret", "print the Kubernetes Secret manifest")):
        command = commands.add_parser(name, help=text)
        command.add_argument("--env-file", required=True, type=Path)
        command.add_argument("--namespace", default="jobcopilot", help="helm, yaml")
        command.add_argument("--secret-name", default=DEFAULT_SECRET_NAME)
        if name == "secret":
            continue
        command.add_argument("--mode", required=True, choices=("compose", "helm", "yaml"))
        command.add_argument("--project", default="jobcopilot", help="compose project name")
        command.add_argument("--release", default="jobcopilot", help="helm release name")
        command.add_argument("--host", default="jobcopilot.local", help="ingress host (helm, yaml)")
        command.add_argument("--image-prefix", default="localhost/", help="registry prefix")
        command.add_argument("--image-tag", default="", help="required for helm and yaml")
        command.add_argument("--build", action="store_true", help="compose: build the images")
        command.add_argument("--values", action="append", default=[],
                             help="extra Helm values or Compose override file")
        command.add_argument("--kubectl", default="kubectl", help='e.g. "sudo -n kubectl"')
        command.add_argument("--helm", default="helm")
        command.add_argument("--timeout", default="15m")
        command.add_argument("--pause-traffic", action="store_true",
                             help="deploy without the ingress, to check a migration before users return")
        command.add_argument("--adopt-namespace", action="store_true")
        command.add_argument("--previous-secret",
                             help="Secret the existing data volumes were created with")
        command.add_argument("--credentials-rotated", action="store_true",
                             help="the data stores already use the credentials in the file")
    return parser


def execute(args: argparse.Namespace) -> None:
    if args.command == "init":
        init_env(args.env_file, args.admin_email, REPO / ".env.example")
        print(f"Created {args.env_file}; add the external provider key before deploying")
        return
    if not args.env_file.is_file():
        raise DeployError(f"Variable file not found: {args.env_file}")
    env = read_env(args.env_file)
    problems = validate(env)
    if problems:
        raise DeployError("Invalid configuration:\n  " + "\n  ".join(problems))
    if args.command == "secret":
        print(secret_manifest(env, args.namespace, args.secret_name))
        return
    if args.mode != "compose" and not args.image_tag:
        if args.command == "up":
            raise DeployError("--image-tag is required for helm and yaml")
        args.image_tag = "validate"
    if args.mode == "yaml" and args.values:
        raise DeployError("--values applies to compose and helm; plain YAML would ignore it")
    mode = check_rendering(args, env)
    if args.command == "validate":
        print(f"Configuration is valid for {args.mode}")
        return
    if args.mode == "compose":
        deploy_compose(args, env)
    else:
        deploy_cluster(args, env, mode)
    print(f"Deployed with {args.mode}")


def main(argv: Optional[List[str]] = None) -> int:
    try:
        execute(build_parser().parse_args(argv))
    except DeployError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    # upload_migration imports "deploy"; it must be this module, so that DeployError is one class.
    sys.modules.setdefault("deploy", sys.modules[__name__])
    sys.exit(main())
