# Deploy from one private variable file

`scripts/deploy.py` installs or upgrades JobCopilot with Docker Compose, Helm or plain YAML with Kustomize from a single private variable file. No template needs editing. It needs Python 3.9+, plus `docker-compose` for Compose, or `kubectl` (and `helm` for the chart) for a cluster.

## New environment

Generate internal credentials once. The file is created owner-readable only and is never overwritten; deploying, upgrading and retrying never regenerate it. Then add the key of your AI provider (and any other optional settings). Write one `KEY=VALUE` per line without quotes. The file is read as text and never executed.

```bash
python3 scripts/deploy.py init --env-file private.env --admin-email you@example.com
```

## The three commands

```bash
python3 scripts/deploy.py up --mode compose --env-file private.env --build

python3 scripts/deploy.py up --mode helm --env-file private.env \
  --namespace jobcopilot --release jobcopilot --host jobcopilot.local --image-tag <tag>

python3 scripts/deploy.py up --mode yaml --env-file private.env \
  --namespace jobcopilot --host jobcopilot.local --image-tag <tag>
```

Add `validate` in place of `up` to check the file and render the templates without changing anything. `helm` and `yaml` need images the cluster nodes can pull or already hold, named `<prefix>jobcopilot-{backend,ai-service,frontend}:<tag>` (`--image-prefix` defaults to `localhost/`).

## Target options

| Option | Paths | Meaning |
|---|---|---|
| `--project` | Compose | project name, also the container name prefix (default `jobcopilot`) |
| `--namespace`, `--release` | Helm, YAML | namespace and Helm release |
| `--host` | Helm, YAML | ingress host |
| `--image-prefix`, `--image-tag` | all | images to run; with `--build`, Compose builds them |
| `--kubectl`, `--helm` | Helm, YAML | command to run, for example `"sudo -n kubectl"` |
| `--values` | Compose, Helm | extra Compose override or Helm values file |
| `--pause-traffic` | Helm, YAML | deploy without the ingress, to check a migration before users return |
| `--secret-name` | Helm, YAML | Kubernetes Secret (default `jobcopilot-secrets`; the YAML manifests expect this name) |

## Variables

Each credential has one input. The deployment templates derive every other name, so never state the same value twice; a file that gives an alias a different value is refused. All keys in this table are required.

| Variable | Derived names | Used by | Sensitive |
|---|---|---|---|
| `ADMIN_EMAIL` | - | backend | no |
| `ADMIN_PASSWORD` | - | backend | yes |
| `JWT_SECRET` | - | backend | yes |
| `INTERNAL_API_KEY` | - | backend, AI service, AI worker | yes |
| `POSTGRES_DB` | `SPRING_DATASOURCE_URL` | PostgreSQL, backend | no |
| `POSTGRES_USER` | `SPRING_DATASOURCE_USERNAME` | PostgreSQL, backend | no |
| `POSTGRES_PASSWORD` | `SPRING_DATASOURCE_PASSWORD` | PostgreSQL, backend | yes |
| `RABBITMQ_USERNAME` | `SPRING_RABBITMQ_USERNAME`, `RABBITMQ_DEFAULT_USER` | RabbitMQ, backend, AI service, AI worker | no |
| `RABBITMQ_PASSWORD` | `SPRING_RABBITMQ_PASSWORD`, `RABBITMQ_DEFAULT_PASS` | RabbitMQ, backend, AI service, AI worker | yes |
| `REDIS_PASSWORD` | `REDISCLI_AUTH` | Redis, backend, AI service, AI worker | yes |
| `MINIO_ACCESS_KEY` | `MINIO_ROOT_USER` | MinIO, backend, AI service, AI worker | no |
| `MINIO_SECRET_KEY` | `MINIO_ROOT_PASSWORD` | MinIO, backend, AI service, AI worker | yes |
| `MINIO_MODEL_BUCKET` | - | AI service, AI worker | no |
| `LLM_TEXT_MODEL` | - | AI service, AI worker | no |

An API key is additionally required for the provider prefix of `LLM_TEXT_MODEL` (`gemini/` needs `GEMINI_API_KEY`, `openai/` needs `OPENAI_API_KEY`, `anthropic/` needs `ANTHROPIC_API_KEY`, `vertex_ai/` needs `VERTEX_CREDENTIALS`). Everything else in `.env.example` is optional. Shell variables never override the selected file.

## Where the values go

- **Compose**: the script writes `<variable-file>.d/` (owner-only) with a separate file for the backend and for the AI processes, so each container receives only what it reads. Keep it for `docker compose ... down`; it holds the same secrets as the variable file.
- **Helm and YAML**: the script creates the namespace and one Secret with the canonical keys, then deploys with `secrets.existingSecret` (Helm) or the Secret reference in the manifests (YAML). Compose-only settings and in-network addresses are left out.

## Which value wins

| Setting | Compose | Helm and YAML |
|---|---|---|
| Runtime mode | `SPRING_PROFILES_ACTIVE` (default `dev`) sets the Spring profile and the AI processes' `ENV` | the same key; without it the chart or manifest value applies. A file that contradicts Helm values already set to something other than `dev` is refused |
| Upload storage | a named volume (`STORAGE_TYPE=local`) | always MinIO. Any other `STORAGE_TYPE` is refused: the templates provide no shared volume, and the backend has no `s3` or `oss` adapter |
| Broker address | the in-network service | the in-chart service, or `backend.managed.rabbitmqHost` and `rabbitmqPort`. A different `RABBITMQ_HOST` or `RABBITMQ_PORT` in the file is refused |

Production (`prod`) requires `INTERNAL_API_KEY`, and leaves `JWT_ACCESS_EXPIRATION` at one hour unless you set it; a file that sets the 24-hour development lifetime is refused. A deploy that would take a running production installation back to development mode is refused unless the file says `SPRING_PROFILES_ACTIVE=dev`.

## Managed services (Helm only)

Set `global.infraMode=managed` in a values file. The chart then needs:

- `backend.managed.postgresUrl`, `rabbitmqHost`, `rabbitmqPort`, `redisHost` and `redisPort`. Only plain AMQP on the default virtual host is supported: no TLS, `amqps` or custom virtual host.
- `aiService.minioEndpoint`: a MinIO-compatible endpoint. It must keep its data.
- `networkPolicy.managed.<service>.peers` for `postgres`, `rabbitmq`, `redis` and `minio`: a CIDR, or a namespace selector together with a pod selector.
- `networkPolicy.managed.postgres.port` and `minio.port` when they differ from `5432` and `443`. A network policy matches the port the target really listens on, so an endpoint on `:9000` needs `minio.port: 9000`. With a wrong port the AI service waits for storage without logging an error and never becomes ready.

The backend creates the upload bucket only when it starts. If the endpoint could not be reached then, readiness still succeeds but every upload fails: restart the backend once the endpoint is reachable.

## Restarts

A deploy restarts only the workloads that read a value that changed; a run without changes restarts nothing. The pending restarts are recorded on the Secret before any workload is changed. If a rollout fails or is interrupted, fix the cause and run the same command again: it finishes the recorded restarts and clears the record only after the new pods are ready.

## Upgrading from releases that kept uploads on pod disks

Earlier Kubernetes installations stored uploads in an `emptyDir`. `up` refuses to replace those pods until their files are moved: follow [Moving uploads off backend pod disks](upload-migration.md) **before** running `helm upgrade`, `kubectl apply` or a GitOps sync.

## What it refuses, and how to migrate

- A missing or empty required key, a conflicting alias, or a password that used to be a shipped default (`resume_pass`, `guest`, `minioadmin`). Releases before this one shipped those defaults: change them in the running data stores first (`ALTER USER` for PostgreSQL, `rabbitmqctl change_password` for RabbitMQ; MinIO and Redis take the new value on restart), put the new values in the file, and pass `--credentials-rotated` once.
- Compose data volumes whose credentials it has no record of (no `<env-file>.d/<project>/compose.env` from an earlier run), or whose recorded credentials differ from the file. Put the deployed values in the file and pass `--credentials-rotated` once.
- Database upgrade settings that would skip or falsify migrations: `FLYWAY_BASELINE_ON_MIGRATE=true`, `FLYWAY_BASELINE_VERSION`, or `SPRING_FLYWAY_ENABLED=false` with `prod`. Delete those lines; see [Database Initialization vs. Migration](DOCKER_DEPLOY.md#database-initialization-vs-migration).
- A namespace it did not create. Pass `--adopt-namespace` only if the namespace belongs to this installation.
- A Secret whose credentials differ from the file. Copy the deployed values into the file; it never rotates a credential for you.
- Data volumes without the Secret they were created with. When moving from a chart-managed Secret, pass `--previous-secret <old name>`; the credentials are compared and carried into the new Secret.
- Nothing is ever deleted: no volume, account or Secret.
