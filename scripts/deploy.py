#!/usr/bin/env python3
"""Deploy JobCopilot with Compose, Helm or plain YAML from one private variable file.

The variable file is read as literal KEY=VALUE text and is never executed. Every command
validates it before touching any resource, and no output ever contains a value.
"""

import argparse
import base64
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
from typing import Dict, List, Optional

REPO = Path(__file__).resolve().parent.parent
K8S_DIR = REPO / "docs/deployment/k8s"
DB_DIR = REPO / "backend/app/src/main/resources/db"
NAMESPACE_LABEL = "jobcopilot.io/managed-by"
NAMESPACE_OWNER = "deploy-py"
RESTART_PENDING = "jobcopilot.io/restart-pending"
MANAGED_KEYS = "jobcopilot.io/managed-keys"
DEFAULT_SECRET_NAME = "jobcopilot-secrets"
INIT_CONFIGMAP = "jobcopilot-postgres-init"

Env = Dict[str, str]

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
}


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
    production = "prod" in env.get("SPRING_PROFILES_ACTIVE", "").split(",")
    if production and env.get("SPRING_FLYWAY_ENABLED", "").lower() == "false":
        problems.append("remove SPRING_FLYWAY_ENABLED=false: the prod profile must upgrade the database")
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
    return problems + upgrade_problems(env)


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


def secret_manifest(env: Env, namespace: str, name: str, restart_pending: bool = False) -> str:
    data = secret_data(env)
    annotations = {MANAGED_KEYS: ",".join(sorted(data))}
    if restart_pending:
        annotations[RESTART_PENDING] = "true"
    return json.dumps(
        {
            "apiVersion": "v1",
            "kind": "Secret",
            "type": "Opaque",
            "metadata": {"name": name, "namespace": namespace, "annotations": annotations},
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

    def ensure_secret(self, env: Env, name: str, previous: Optional[str],
                      rotated: bool) -> bool:
        """Create or update the Secret; return True when running pods must be restarted."""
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
        wanted = secret_data(env)
        if not rotated:
            check_existing_secret(current, wanted)
        annotations = found["metadata"].get("annotations", {}) if found else {}
        pending = RESTART_PENDING in annotations
        removed = set(filter(None, annotations.get(MANAGED_KEYS, "").split(","))) - set(wanted)
        if found and not removed and all(current.get(key) == value for key, value in wanted.items()):
            return pending
        # Recorded on the Secret so that a deploy failing after this point still restarts later.
        restart = baseline is not None
        self.apply(secret_manifest(env, self.namespace, name, restart_pending=restart))
        return restart


def image_overrides(args: argparse.Namespace) -> Dict[str, str]:
    return {
        service: f"{args.image_prefix}jobcopilot-{service}"
        for service in ("backend", "ai-service", "frontend")
    }


def helm_command(args: argparse.Namespace, verb: List[str], secret_name: str) -> List[str]:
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
    command = shlex.split(args.helm) + verb + [
        args.release, str(K8S_DIR / "helm/jobcopilot"), "-n", args.namespace,
        "--set-file", f"postgres.initSql={DB_DIR / 'init.sql'}",
    ]
    for values in args.values:
        command += ["-f", values]
    for key, value in settings.items():
        command += ["--set-string" if key.endswith("tag") else "--set", f"{key}={value}"]
    return command


def write_overlay(args: argparse.Namespace, directory: Path) -> Path:
    shutil.copytree(K8S_DIR / "plain-yaml/base", directory / "base")
    overlay = directory / "overlay"
    overlay.mkdir()
    host_patch = json.dumps([{"op": "replace", "path": "/spec/rules/0/host", "value": args.host}])
    kustomization = {
        "apiVersion": "kustomize.config.k8s.io/v1beta1",
        "kind": "Kustomization",
        "namespace": args.namespace,
        "resources": ["../base"],
        "images": [
            {"name": f"jobcopilot-{service}", "newName": image, "newTag": args.image_tag}
            for service, image in image_overrides(args).items()
        ],
        "patches": [{"target": {"kind": "Ingress", "name": "jobcopilot"}, "patch": host_patch}],
    }
    # JSON is valid YAML, so no YAML library is needed.
    (overlay / "kustomization.yaml").write_text(json.dumps(kustomization, indent=2))
    return overlay


def render_overlay(args: argparse.Namespace) -> str:
    with tempfile.TemporaryDirectory() as directory:
        overlay = write_overlay(args, Path(directory))
        return run(shlex.split(args.kubectl) + ["kustomize", str(overlay)], capture=True)


def deploy_cluster(args: argparse.Namespace, env: Env) -> None:
    cluster = Cluster(args.kubectl, args.namespace)
    name = args.secret_name
    cluster.ensure_namespace(args.adopt_namespace)
    restart = cluster.ensure_secret(env, name, args.previous_secret, args.credentials_rotated)
    if args.mode == "helm":
        run(helm_command(args, ["upgrade", "--install"], name) + ["--wait", "--timeout", args.timeout])
    else:
        config = cluster.kubectl(
            "create", "configmap", INIT_CONFIGMAP, "-n", args.namespace,
            f"--from-file={DB_DIR / 'init-db.sh'}", f"--from-file={DB_DIR / 'init.sql'}",
            "--dry-run=client", "-o", "json",
        )
        cluster.apply(config)
        cluster.apply_workloads(render_overlay(args))
    if restart:
        cluster.kubectl("rollout", "restart", "deployment,statefulset", "-n", args.namespace)
        cluster.kubectl("annotate", "secret", name, "-n", args.namespace, f"{RESTART_PENDING}-")
    for kind in ("statefulset", "deployment"):
        for item in cluster.kubectl("get", kind, "-n", args.namespace, "-o", "name").split():
            cluster.kubectl("rollout", "status", item, "-n", args.namespace,
                            f"--timeout={args.timeout}", capture=False)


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


def check_rendering(args: argparse.Namespace, env: Env) -> None:
    """Render the chosen templates without contacting or changing any target."""
    if args.mode == "compose":
        with tempfile.TemporaryDirectory() as directory:
            command, process = compose_environment(args, env, Path(directory))
            run(command + ["config", "--quiet"], env=process, capture=True)
    elif args.mode == "helm":
        run(helm_command(args, ["template"], args.secret_name), capture=True)
    else:
        render_overlay(args)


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
    check_rendering(args, env)
    if args.command == "validate":
        print(f"Configuration is valid for {args.mode}")
        return
    if args.mode == "compose":
        deploy_compose(args, env)
    else:
        deploy_cluster(args, env)
    print(f"Deployed with {args.mode}")


def main(argv: Optional[List[str]] = None) -> int:
    try:
        execute(build_parser().parse_args(argv))
    except DeployError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
