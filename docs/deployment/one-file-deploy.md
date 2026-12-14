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

## What it refuses, and how to migrate

- A missing or empty required key, a conflicting alias, or a password that used to be a shipped default (`resume_pass`, `guest`, `minioadmin`). Releases before this one shipped those defaults: change them in the running data stores first (`ALTER USER` for PostgreSQL, `rabbitmqctl change_password` for RabbitMQ; MinIO and Redis take the new value on restart), put the new values in the file, and pass `--credentials-rotated` once.
- Compose data volumes whose credentials it has no record of (no `<env-file>.d/<project>/compose.env` from an earlier run), or whose recorded credentials differ from the file. Put the deployed values in the file and pass `--credentials-rotated` once.
- Database upgrade settings that would skip or falsify migrations: `FLYWAY_BASELINE_ON_MIGRATE=true`, `FLYWAY_BASELINE_VERSION`, or `SPRING_FLYWAY_ENABLED=false` with `prod`. Delete those lines; see [Database Initialization vs. Migration](DOCKER_DEPLOY.md#database-initialization-vs-migration).
- A namespace it did not create. Pass `--adopt-namespace` only if the namespace belongs to this installation.
- A Secret whose credentials differ from the file. Copy the deployed values into the file; it never rotates a credential for you.
- Data volumes without the Secret they were created with. When moving from a chart-managed Secret, pass `--previous-secret <old name>`; the credentials are compared and carried into the new Secret.
- Nothing is ever deleted: no volume, account or Secret.
