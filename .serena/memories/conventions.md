# Conventions

## Git & Docs
- Conventional Commits (`feat(scope):`, `fix(scope):`, `chore(deps):`, etc.) using `.gitmessage`.
- Short-lived branches off `main`/`develop`: `feat/`, `fix/`, `hotfix/`, `chore/`, `docs/`, `refactor/`, `test/`, `perf/`, `ci/`, `style/` (`docs/BRANCHING_AND_COMMITS.md`).
- Code comments and technical docs in English; user-facing UI text localized in `en`, `zh-CN`, `zh-TW`.

## Formatting
- Java: 4-space indent, UTF-8, `-parameters` compiler flag.
- Frontend: Prettier (2 spaces, `printWidth: 100`, single quotes, semicolons, LF, `arrowParens: always`); ESLint enforces `eqeqeq`, `no-var`, warns on `console.log` (allow error/warn/info).
- Python: Black 24.10 + Ruff 0.8.4.

## Backend Architecture (Hexagonal / DDD)
- `domain` module must have zero Spring/JPA/Hibernate/Lombok imports; only Java stdlib + `types`.
- Domain entities are plain Java; JPA `@Entity` classes live in `infrastructure/persistence/entity/`.
- Ports (`*Port`, `*Repository`) defined in `domain`; adapters (`*Adapter`, `*RepositoryImpl`, `*JpaRepository`) in `infrastructure`.
- `@Transactional` lives only in `app` services; never inject `JpaRepository`/`RabbitTemplate` into `app` services.
- Never perform network I/O (HTTP, Redis, MQ send, external files) inside `@Transactional`. Async messages must write to `outbox_messages` in the same DB transaction; `OutboxRelayScheduler` publishes to RabbitMQ.
- All `@Transactional` must set explicit `timeout` (30s pure DB, 60s batch); read queries use `readOnly = true`; cross-aggregate writes use `REQUIRES_NEW` or separate services; aggregate roots use `@Version` (`docs/transactional-strategy.md`).
- Lombok: use `@RequiredArgsConstructor`, `@Slf4j`, `@Getter` (avoid `@Data`). MapStruct for DTO <-> entity mapping.

## Frontend
- Path alias `@/` -> `frontend/src/`.
- State management: Zustand (`src/store/*.store.ts`), not Redux.
- API calls go through `apiClient` (`src/services/api.ts`: JWT attach/refresh on 401, `Accept-Language`, transient GET retry, 30s timeout); services are plain exported functions/objects, not classes.
- UI primitives from `@/components/ui/` (shadcn/ui) + Tailwind classes (avoid inline styles).
- Support `AbortSignal` for cancellable requests/polling.

## AI Service
- All env config centralized in `app/config.py`; LLM calls only via LiteLLM (`app/services/llm_client.py`), never direct provider SDKs in business code.
- `ai-service` and `ai-worker` share one Docker image; different commands (`uvicorn app.main:app` vs `python -m app.worker_main`).
