# AGENTS.md

Operating guide for AI coding agents working in this repository. Human contributors should read [CONTRIBUTING.md](CONTRIBUTING.md); this file links there instead of repeating it.

## Project overview

JobCopilot is an AI career assistant: resume parsing and versioning, pgvector + LightGBM job matching, and async AI chat.

- `backend/`: Java 25, Spring Boot 3.5, hexagonal Maven multi-module. See [backend/AGENTS.md](backend/AGENTS.md).
- `ai-service/`: Python 3.11, FastAPI + LiteLLM API and RabbitMQ worker. See [ai-service/AGENTS.md](ai-service/AGENTS.md).
- `frontend/`: React 19, Vite, TypeScript SPA served by Nginx. See [frontend/AGENTS.md](frontend/AGENTS.md).
- Infrastructure: PostgreSQL 15 + pgvector, RabbitMQ, Redis, MinIO, wired in `docker-compose.yml`.
- Deployment: `scripts/deploy.py` deploys Compose, Helm and plain YAML from one private variable file and ships no default passwords. See [docs/deployment/one-file-deploy.md](docs/deployment/one-file-deploy.md).
- Kubernetes keeps uploads in MinIO. `deploy.py` refuses to replace backend pods that still hold uploads on their own disk until `scripts/upload_migration.py` has copied and verified them; see [docs/deployment/upload-migration.md](docs/deployment/upload-migration.md). Deploys restart only the workloads that read a changed value: a new setting must be covered by `consumes()` in `deploy.py`.
- MinIO uses a digest-pinned Chainguard image. When changing it, verify old data stays readable with `scripts/check-minio-volume-compat.sh` (needs the previous image).

Further reading: [README.md](README.md), [docs/architecture/Architecture.md](docs/architecture/Architecture.md), ADRs in [docs/adr/](docs/adr/).

## Repository map

- `contracts/ai-chat/v1/`: shared backend <-> AI service chat contract.
- `docs/adr/`: architecture decisions (hexagonal, pgvector, RabbitMQ outbox, Redis, embedding port, Compose networks).
- `docs/i18n/<lang>/`: translations of English docs.
- `scripts/`: repo checks (`check-ai-chat-schema-sync.py`, `check-version-sync.sh`, `check-markdown-links.py`) and release tooling.
- `middleware/postgres/`: database container setup.

## Hard invariants

Do not violate these. Ask before changing any of them.

1. The domain module must not depend on Spring or JPA. Backend layers follow `trigger -> api -> app -> domain`, with `infrastructure` as adapters. ArchUnit tests enforce this.
2. Never send MQ messages or call external HTTP/Redis inside a business DB transaction. AI commands go through the transactional Outbox with confirmed retries; consumers deduplicate by `requestId`.
3. AI reply and compaction results apply only to a matching `PENDING` `requestId`.
4. Schema changes must stay in sync across all four places:
   - Flyway migrations in `backend/app/src/main/resources/db/migration/`
   - Dev `backend/app/src/main/resources/db/init.sql` (`vector(1536)` on a single line; HNSW indexes need <= 2000 dims)
   - The `db-migrate` service in `docker-compose.yml` (runs `SchemaUpgrader` from the backend image)
   - `AiChatSchemaHealthIndicator` in `backend/app/src/main/java/io/jobcopilot/resumeassistant/configuration/`
   - The recognized states in `backend/app/src/main/resources/db/schema/known-states.txt`, regenerated as described in the migration `README.md`
5. Refresh tokens live in HttpOnly cookies. Sensitive config values are masked in logs and responses.

## Workflow

- Behavior changes are test-first: write a failing test, make it pass, then refactor.
- Keep changes scoped to the task. No unrequested refactors, features, or dependency additions.
- Never hardcode secrets, keys, or tokens. Read them from environment variables; document new ones in `.env.example`.
- If you find an existing hardcoded secret, stop and report it instead of editing it.

## Verification

Before calling a change done, run the checks for every service you touched (these mirror `.github/workflows/ci.yml`):

| Area | Directory | Command |
|------|-----------|---------|
| Backend | `backend/` | `mvn test --batch-mode` |
| AI service | `ai-service/` | `ruff check . && black --check . && pytest --timeout=60 -q` |
| Frontend | `frontend/` | `npm run lint && npm run type-check && npm run test:run` |
| Schema / AI chat contract | repo root | `python3 scripts/check-ai-chat-schema-sync.py` |
| Deployment tool and templates | repo root | `python3 -m unittest discover -s scripts -p 'test_deploy*.py'` (needs helm, kubectl, Compose) and `docs/deployment/k8s/scripts/validate-manifests.sh` |

Run the schema check whenever you touch migrations, `init.sql`, `contracts/ai-chat/`, or the AI chat persistence code.

## Git

- Conventional Commits: `type(scope)!: subject`. Use the template in [.gitmessage](.gitmessage).
- Use short-lived topic branches. Changes to `main` and `develop` require a PR and at least one approval from a reviewer other than the author. Never push directly to either branch. Details in [docs/BRANCHING_AND_COMMITS.md](docs/BRANCHING_AND_COMMITS.md).
- Resolve review conversations before merging. New reviewable commits invalidate approvals. Keep the `documentation-version` and `Service tests` checks available for every PR to either branch, including documentation-only PRs.

## Code intelligence tools

- Order of use: read `aoci.txt` (and its volumes) for project context, then CodeGraph to locate code and call paths, then Serena for symbol-level lookup and refactoring.
- `aoci.txt`, `aoci.code.txt`, `aoci.meta.txt`, and `aoci.database.txt` are maintained only through the aoci tools. Never edit them by hand.
- Never run any tool's `init` command.
- `.aoci/`, `.codegraph/`, `.serena/`, `.tower/`, and `.ua/` are tool-managed. Do not edit them.

## Docs and i18n

- Docs with translations under `docs/i18n/zh-Hans-CN/` and `docs/i18n/zh-Hant-TW/` must have every translation updated in the same change as the English source.
- UI strings must be added to all of `frontend/src/locales/en.json`, `zh-CN.json`, and `zh-TW.json`. `i18nParity.test.ts` enforces parity.
- If you change anything an `AGENTS.md` documents, update that `AGENTS.md`.
