# JobCopilot — Core

AI career platform: resume/job parsing -> pgvector semantic recall -> LightGBM ranking -> LLM copilot chat + incremental feedback training.

## Source Map
- `frontend/`: React 19 SPA + Nginx reverse proxy (sole public entry point).
- `backend/`: Java 25 / Spring Boot 3.5 Maven multi-module (`types`, `domain`, `api`, `infrastructure`, `trigger`, `app`); REST, auth, workflows, pgvector persistence.
- `ai-service/`: Python 3.11 FastAPI (`app.main:app`) + RabbitMQ worker (`app.worker_main`, LightGBM retraining).
- `contracts/ai-chat/`: JSON Schemas shared by backend & AI service.
- `eval/`: offline AI evaluation datasets (`data/`) and `run_eval.py`.
- `docs/`: ADRs (`adr/`), API specs (`api/`), deployment (`deployment/`), i18n (`i18n/`).
- `middleware/postgres/`, `scripts/`: custom PG image and repo automation.
- `.skill/jobcopilot-codebase/`: supplementary contributor guide (code/tests/configs/ADRs win on conflict).
- `aoci.txt` + `aoci.code.txt`: AOCI repository cognition index.

## Cross-Cutting Invariants
- Only frontend Nginx maps a host port (`${FRONTEND_HOST_PORT:-80}:8080`). `VITE_API_BASE_URL` must be empty or relative (`/api`) so requests stay behind Nginx.
- Three Docker networks: `public-network` (frontend+backend), `internal-network` (backend+ai-service+ai-worker+rabbitmq+redis+minio), `db-network` (backend+postgres). `backend` is the only multi-homed service.
- Backend <-> AI service HTTP calls authenticate via `X-Internal-API-Key` (`INTERNAL_API_KEY`; empty skips check in dev).
- `LLM_EMBEDDING_MODEL_DIMENSION` (default 1536) must match across backend, AI service, and pgvector schema; changing it requires re-indexing vectors.
- `VERSION` at repo root is the single source of truth for semver across all services (`scripts/bump-version.sh`).
- Frontend/backend/AI service share resume files via `shared-storage` volume (backend read-write, AI read-only); LightGBM artifacts go through MinIO + Redis Pub/Sub reload.

## Memory Graph
- Language/framework versions and local host JDK/Python quirks: `mem:tech_stack`.
- Local dev, build, test, and lint commands: `mem:suggested_commands`.
- Cross-module coding style, Git rules, and architectural invariants: `mem:conventions`.
- Required verification commands before finishing a task: `mem:task_completion`.
- Maven modules, Hexagonal boundaries, Outbox, and Flyway dev/prod split: `mem:backend/core`.
- React/Vite structure, Zustand, API client, i18n, and Vitest setup: `mem:frontend/core`.
- FastAPI/worker entrypoints, LiteLLM, MQ queues, and model registry: `mem:ai-service/core`.
