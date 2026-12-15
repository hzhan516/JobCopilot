# Task Completion Gates

Run checks for every touched module before declaring a task done.

## Backend (`cd backend`, `JAVA_HOME=/usr/lib/jvm/java-25-openjdk`)
1. `mvn test --batch-mode -Dtest="!*ArchitectureTest*" -Dsurefire.failIfNoSpecifiedTests=false -Ddependency-check.skip=true`
2. `mvn test --batch-mode -Dtest="*ArchitectureTest*,!AppLayerArchitectureTest" -Dsurefire.failIfNoSpecifiedTests=false` (`AppLayerArchitectureTest` is temporarily excluded in CI pending app-layer refactor).
3. JaCoCo gates on `verify`: >=60% instruction/line, >=40% branch (excludes `config`, `dto`, `request`, `response`, `exception`, `entity`, `*Application`).
4. If AI chat schemas/contracts changed: `python3 scripts/check-ai-chat-schema-sync.py` (from repo root).

## Frontend (`cd frontend`)
1. `npm run lint`
2. `npm run type-check`
3. `npm run format:check`
4. `npm run test:coverage`
5. `npm run build`

## AI Service (`cd ai-service`, Python 3.11 venv)
1. `ruff check .`
2. `black --check .`
3. `pytest --timeout=60 --cov=app --cov-report=xml --cov-report=term -q`

## Cross-Cutting
- Version changes: `./scripts/check-version-sync.sh`
- Markdown/docs changes: `python3 scripts/check-markdown-links.py`
- Memory reference check after memory edits: `serena memories check` from project root.
