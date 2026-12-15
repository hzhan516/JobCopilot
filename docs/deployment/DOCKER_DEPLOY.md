<!-- Language Switcher -->
> [English](DOCKER_DEPLOY.md) | [简体中文](../i18n/zh-Hans-CN/deployment/DOCKER_DEPLOY.md) | [繁體中文](../i18n/zh-Hant-TW/deployment/DOCKER_DEPLOY.md)

# Docker/Podman Deployment Guide

For all three deployment paths from one variable file, see [one-file deployment](one-file-deploy.md).

## Requirements

- **Docker**: 20.10+ or **Podman**: 4.0+
- **Docker Compose**: 2.0+ or **podman-compose**: 1.0+
- Memory: at least 4GB free RAM
- Disk: at least 10GB free space

## Quick Start

### 1. Configure Environment Variables

**Recommended: Use the Web Configurator**

Open `docs/deployment/env-setup.html` directly in your browser (no server needed):

1. Select your language (EN / 简体中文 / 繁體中文) from the top-right
2. Fill in the required fields (marked with a red asterisk)
3. Click **Generate** next to secret fields (e.g. `JWT_SECRET`, `INTERNAL_API_KEY`) for secure random values
4. Review the progress indicator at the top to ensure all required variables are set
5. Click **Download .env** and save it to the project root directory

**Alternative (CLI):**

```bash
# Copy the environment template
cp .env.example .env

# Edit .env and fill in required values
vim .env
```

Required variables:

- `JWT_SECRET`: JWT signing key (must be changed in production)
- A LiteLLM-compatible model service key, e.g. `GEMINI_API_KEY`, `OPENAI_API_KEY`, or `ANTHROPIC_API_KEY`
- `LLM_TEXT_MODEL`, `LLM_VISION_MODEL`, and `LLM_EMBEDDING_MODEL`: model names matching the selected service prefix
- `LLM_EMBEDDING_MODEL_DIMENSION`: embedding output dimension (must match the selected model, default 1536)
- `CAPTCHA_ENABLED`: Enable CAPTCHA verification for auth endpoints (`true`/`false`, default `true`)
- `CAPTCHA_TOLERANCE`: Slider tolerance in pixels (default `8`)
- `CAPTCHA_MAX_ATTEMPTS`: Maximum verification attempts per challenge (default `5`)
- `CAPTCHA_TOKEN_EXPIRY`: Token cache TTL in seconds (default `300`)

By default the project can use Gemini models via LiteLLM, so local development only needs `GEMINI_API_KEY` unless you choose another provider.

Google Cloud ADC is optional. It is only needed if you actively configure LiteLLM to use Vertex AI models.
Note: If you change the LLM provider, models, or dimensions in .env while the system is running, you must execute "docker compose up -d" to apply the new environment variables. A simple restart will not take effect.

### 2. Start Services

#### Using Docker

```bash
# Build and start all services
docker-compose up -d

# View logs
docker-compose logs -f

# Stop services
docker-compose down

# Stop and remove data volumes (use with caution)
docker-compose down -v
```

#### Using Podman

```bash
# Method 1: podman-compose
podman-compose up -d

# Method 2: native podman compose (Podman 3.0+)
podman compose up -d

# View logs
podman-compose logs -f

# Stop services
podman-compose down
```

### 3. Verify Service Status

```bash
# View all container statuses
docker-compose ps
# or
podman-compose ps

# Health checks through the public Nginx entry point
curl http://localhost/health
curl http://localhost/api/actuator/health

# AI service is internal by default; check it from inside the container
docker compose exec ai-service python -c "import urllib.request; print(urllib.request.urlopen('http://localhost:8000/health').read().decode())"
```

## Service Endpoints

| Service          | Address                              | Description          |
|------------------|--------------------------------------|----------------------|
| Frontend UI      | http://localhost                     | Job seeker interface |
| Backend API      | http://localhost/api                 | REST API (Proxied)   |
| System Health    | http://localhost/health              | Global health check  |

## Service Responsibilities

### AI Service (Python FastAPI)

In addition to resume/job parsing, embedding generation, ranking, and conversation, the AI service now includes an **incremental model training loop**:

1. **Job Dataset Sync**: When a job is successfully parsed, the backend writes it to the `job_dataset` table (training corpus).
2. **Score Label Consumption**: When a user scores a job, the backend sends a score label message to the `ai.queue.feedback` queue.
3. **Feedback Buffering**: The AI worker converts feedback into labeled feature samples and stores them in a Redis buffer.
4. **LightGBM Retraining**: When the sample threshold (`MIN_SAMPLES_FOR_RETRAIN=10`) is reached, the worker combines buffered feedback with baseline features, trains a LightGBM ranker, and writes versioned artifacts such as `ranker_model_<version>.txt` plus `latest_meta.json` to MinIO.
5. **Hot Reload**: The model manager loads the latest model from MinIO and reloads it when the worker publishes a Redis `ai.model.reload` notification.

`POST /api/v1/admin/recompute-model` is kept for compatibility and returns a deprecation message; scheduled retraining is handled by `ai-worker`.

## Common Commands

### View Logs

```bash
# All service logs
docker-compose logs -f

# Specific service logs
docker-compose logs -f backend
docker-compose logs -f ai-service
docker-compose logs -f postgres
docker-compose logs -f redis
```

### Restart Services

```bash
# Restart all services
docker-compose restart

# Restart specific service
docker-compose restart backend
```

### Rebuild Services

```bash
# Rebuild and start (after code updates)
docker-compose up -d --build

# Rebuild only a specific service
docker-compose up -d --build backend
```

### Enter a Container

```bash
# Enter backend container
docker-compose exec backend sh

# Enter database container
docker-compose exec postgres psql -U resume_user -d resume_assistant
```

## Data Persistence

Data is persisted via Docker volumes:

- `postgres-data`: PostgreSQL database data
- `rabbitmq-data`: RabbitMQ message queue data
- `redis-data`: Redis cache and state data
- `shared-storage`: Uploaded resume files (shared between backend and AI service)

```bash
# List volumes
docker volume ls

# Backup data (PostgreSQL)
docker-compose exec postgres pg_dump -U resume_user resume_assistant > backup.sql

# Restore data
docker-compose exec -T postgres psql -U resume_user resume_assistant < backup.sql
```

## Queue Parameter Changes & Reset

RabbitMQ queue arguments are immutable once a queue is created. If application code changes queue declarations (e.g., adding `x-dead-letter-exchange` for DLX/DLQ support), Spring AMQP will fail to re-declare the existing queue with a `406 PRECONDITION_FAILED` error.

### Development Environment

Delete old queues and let Spring AMQP re-declare them on next startup:

```bash
cd backend
./scripts/reset-rabbitmq-queues.sh
```

Then restart the backend container:

```bash
docker-compose up -d --build backend
```

### Production Environment

Plan a maintenance window:
1. Stop producers (backend) to prevent new messages.
2. Drain or back up messages in affected queues.
3. Delete the old queues via the RabbitMQ Management UI or CLI.
4. Restart the backend; Spring AMQP will declare queues with the new parameters.

Alternatively, if message loss is acceptable, use the same `reset-rabbitmq-queues.sh` script.

## Database Initialization vs. Migration

A new `postgres-data` volume is initialized from `backend/app/src/main/resources/db/init.sql`. Every later change is a Flyway migration in `db/migration/`, applied automatically in both profiles:

- **Compose**: the one-shot `db-migrate` service upgrades the database with the backend image before the backend starts. Rebuild the images when you update the code (`docker compose up -d --build`). A `db-migrate` that fails with `ClassNotFoundException` is running an image built before this step existed.
- **Other installations** (Kubernetes, a locally started backend): the backend upgrades at startup. Replicas take turns through a database lock.

### Supported starting states

Back up the database (`pg_dump`) before an upgrade. The schema is recognized before anything is written:

| Database | What happens |
|----------|--------------|
| Empty | All migrations run |
| Migrated by Flyway (any version) | Pending migrations run |
| Built from the current `init.sql`, or the one shipped before V33 | Adopted at the equivalent version |
| Built from the `init.sql` that predates the admin tables, with or without the earlier `db-migrate` replay | Adopted at V24, then completed |
| The same, but wrongly baselined at V32 by the earlier production default | Repaired forward by V33 |

`V34` adds [permanent account deletion](#permanent-account-deletion). Queued commands without a traceable owner are marked `DEAD` with their payload cleared, and commands that were being sent are retried but count as unverified for that account's purge.

Anything else (a foreign or hand-changed schema, an older `init.sql` snapshot, a failed or newer migration history) is refused: the database stays unchanged and the backend does not become ready. The log lists how it differs from the closest known state. Reconcile those objects, or restore a backup made by a supported release, then start again. An upgrade interrupted between two migrations continues on the next start.

### Settings from earlier releases

Remove these lines from your private variable file; the backend, `db-migrate` and `scripts/deploy.py` refuse them:

- `FLYWAY_BASELINE_ON_MIGRATE=true` and `FLYWAY_BASELINE_VERSION` (also with the `SPRING_` prefix).
- `SPRING_FLYWAY_ENABLED=false` with the `prod` profile. With `dev` it is allowed and makes the backend only check that the database is current; `db-migrate` still upgrades under Compose.
- `SPRING_FLYWAY_TARGET`, `SPRING_FLYWAY_TABLE`, `SPRING_FLYWAY_SCHEMAS`, `SPRING_FLYWAY_DEFAULT_SCHEMA` and `SPRING_FLYWAY_LOCATIONS`.

## Permanent account deletion

Self-service deletion and the administrator's **Delete permanently** are refused with `PURGE_UNAVAILABLE` until an operator enables them. An accepted request restricts the account at once and answers `202`; a background worker then removes its database rows, queued and dead-lettered messages, stored files and buffered feedback samples.

### Enabling it

1. Set `INTERNAL_API_KEY` (the backend refuses to start with the switch on and no key). Leave `ACCOUNT_PURGE_ENABLED=false`.
2. Back up the database, then upgrade the database and **every** backend replica together. From `V34` a backend of an earlier release can no longer claim queued commands, and it cannot add data for an account being removed.
3. Upgrade **every** `ai-service` and `ai-worker` replica. A new consumer pauses until the backend answers `/api/internal/ai/work`; an old consumer does not ask at all, so stop all of them.
4. Check that no old container, process or one-off job is still running and that the backend is ready.
5. Set `ACCOUNT_PURGE_ENABLED=true` and recreate the backend.

To disable it, set the switch back to `false`. Accepted tasks still run to completion. Do not roll back to an earlier release while a task is unfinished.

### What a task can report

| State | Meaning | What to do |
|-------|---------|------------|
| `ACCEPTED`, `CLEANING` | Restricted; cleanup is queued or running | Wait |
| `RETRY_WAIT` | Running work has not ended, or a cleanup step failed and will be retried | Check the backend log for the cause |
| `NEEDS_VERIFICATION` | The outcome of a send, a consumer or an upload is unknown, retries are exhausted, or a file is shared with another account | See below |
| `PURGED` | Every controlled copy was removed and checked | Nothing; the task record is kept for 90 days |

A send or upload that may still be running never expires into success. Before recording evidence under **Admin → Users → Permanent deletions**, establish that the process in question can no longer act (for example, it was restarted or its container is gone). Time passing is not evidence.

### What it does not reach

Database and object-storage backups, logs, data already sent to a model provider, and models already trained from feedback are outside this cleanup. So are copies belonging to a conversation, resume or posting that was deleted **before** the upgrade to `V34`: nothing records whose they were, so inspect old dead letters and attachment folders yourself if that matters. Keep your own retention for them. Restoring a backup taken before a purge brings the data back.

## Troubleshooting

### Port Conflicts

If you see port-conflict errors on startup, change the port mapping in `docker-compose.yml`:

```yaml
ports:
  - "8081:8080"  # Map host port to 8081
```

### Out of Memory

If containers restart frequently, it may be due to insufficient memory:

```bash
# View container resource usage
docker stats

# Increase Docker memory limit (Docker Desktop)
```

### 406 PRECONDITION_FAILED (RabbitMQ)

**Symptom**: Backend logs show `channel.close(reply-code=406, reply-text=PRECONDITION_FAILED - inequivalent arg 'x-dead-letter-exchange'...)`.

**Cause**: RabbitMQ already has a queue with the same name but different arguments. Queue arguments are immutable.

**Fix**: Run the queue reset script and restart the backend:
```bash
cd backend && ./scripts/reset-rabbitmq-queues.sh
cd .. && docker-compose up -d --build backend
```

Or completely reset RabbitMQ by recreating its volume:
```bash
docker-compose down -v
docker-compose up -d
```

### "Relation does not exist" (PostgreSQL)

**Symptom**: Backend logs show `ERROR: relation "outbox_message" does not exist`.

**Cause**: The `outbox_message` table was added after the database was already initialized. `docker-entrypoint-initdb.d` only runs on the first initialization.

**Fix**: Manually execute the initialization SQL:
```bash
docker exec -i jobcopilot-postgres \
  psql -U resume_user -d resume_assistant \
  < backend/app/src/main/resources/db/migration/init_outbox_message.sql
```

Or recreate the database volume:
```bash
docker-compose down -v
docker-compose up -d
```

### `FATAL: database "resume_assistant" does not exist` (PostgreSQL)

**Symptom**: Backend or postgres healthcheck fails with `database "resume_assistant" does not exist` or `role "resume_user" does not exist`.

**Cause**: The `postgres-data` volume was already initialized (e.g., with default `postgres` credentials or from a previous project). PostgreSQL `docker-entrypoint-initdb.d` and `POSTGRES_USER`/`POSTGRES_DB` environment variables only apply on the **first** initialization when the data directory is empty.

**Fix**: Delete the volume and re-initialize:
```bash
docker-compose down
docker volume rm <project_name>_postgres-data
docker-compose up -d
```

### Clean Build Cache

```bash
# Clean unused images, containers, and volumes
docker system prune -a --volumes

# Rebuild
docker-compose up -d --build --force-recreate
```

### CAPTCHA Rate Limit Triggered

**Symptom**: `429 Too Many Requests` when requesting a CAPTCHA challenge.

**Cause**: The same IP has exceeded 20 CAPTCHA requests per minute.

**Fix**: Wait 1 minute for the rate-limit cache to expire, or set `CAPTCHA_ENABLED=false` in `.env` to disable CAPTCHA for local testing.

## Production Deployment

1. Edit `.env`:
   ```
   SPRING_PROFILES_ACTIVE=prod
   JWT_SECRET=<strong-secret>
   POSTGRES_PASSWORD=<strong-password>
   RABBITMQ_PASS=<strong-password>
   ```

2. Use production configuration:
   ```bash
   docker compose up -d --build
   ```

3. Configure reverse proxy (Nginx/Traefik)

4. Enable HTTPS (Let's Encrypt)

## Notes

1. **Podman users**:
   - Ensure `podman-compose` is installed
   - Or use `podman compose` (native support in Podman 3.0+)
   - If you encounter permission issues, check SELinux settings

2. **Windows users**:
   - Use WSL2 to run Docker
   - File sharing performance may be slower

3. **Mac users**:
   - Docker Desktop defaults to 2GB memory; increase to 4GB+
