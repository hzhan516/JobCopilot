# Suggested Commands (Linux)

## Full Stack (Docker Compose)
- Setup: `cp .env.example .env` (fill `VITE_GOOGLE_CLIENT_ID`, `JWT_SECRET`, `POSTGRES_*`, `RABBITMQ_*`, `REDIS_PASSWORD`, `MINIO_*`, LLM key).
- Launch: `docker compose --env-file .env up -d --build`
- Health: `curl -f http://localhost/health`
- Infra only (for host-run services): `docker compose --env-file .env up -d postgres redis rabbitmq minio`

## Backend (`cd backend`; prefix with `JAVA_HOME=/usr/lib/jvm/java-25-openjdk` on this host)
- Run API: `mvn spring-boot:run -pl app` (port 8080, servlet context path `/api`).
- Compile/install: `mvn clean install -DskipTests -Ddependency-check.skip=true`
- Unit/integration tests (CI parity): `mvn test --batch-mode -Dtest="!*ArchitectureTest*" -Dsurefire.failIfNoSpecifiedTests=false -Ddependency-check.skip=true`
- Architecture tests: `mvn test --batch-mode -Dtest="*ArchitectureTest*,!AppLayerArchitectureTest" -Dsurefire.failIfNoSpecifiedTests=false`
- Coverage report: `mvn jacoco:report --batch-mode` -> `backend/*/target/site/jacoco/`

## Frontend (`cd frontend`)
- Dev server: `npm run dev` (port 5173, proxies `/api` -> `http://localhost:8080`).
- Unit tests: `npm run test:run` or `npm run test:coverage`
- Acceptance E2E: `npm run test:e2e:acceptance`
- Lint / types / format: `npm run lint`, `npm run type-check`, `npm run format`

## AI Service (`cd ai-service`; activate Python 3.11 venv, e.g. `uv venv --python 3.11 .venv && source .venv/bin/activate`)
- Install: `pip install -r requirements.txt -r requirements-dev.txt`
- API server: `uvicorn app.main:app --reload` (port 8000, `/health/live`)
- Worker: `python -m app.worker_main`
- Tests: `pytest --timeout=60 --cov=app --cov-report=term -q`

## Repo-Level Checks (root)
- AI chat schema sync: `python3 scripts/check-ai-chat-schema-sync.py`
- Version sync: `./scripts/check-version-sync.sh`
- Markdown links: `python3 scripts/check-markdown-links.py`
- Bump version: `./scripts/bump-version.sh <version>`
