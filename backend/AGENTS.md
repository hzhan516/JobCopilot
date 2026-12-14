# backend/AGENTS.md

Java 25, Spring Boot 3.5, Maven multi-module. Root rules in [../AGENTS.md](../AGENTS.md) apply.

## Modules

- `types/`: shared types and constants.
- `domain/`: entities, value objects, ports, business rules. No Spring, no JPA.
- `api/`: DTOs, commands, queries, facades.
- `app/`: application services, schedulers, startup wiring, Flyway migrations (`src/main/resources/db/migration/`), dev `db/init.sql`.
- `infrastructure/`: persistence, storage, messaging, security, external integrations (adapters for domain ports).
- `trigger/`: REST controllers, WebSocket endpoints, MQ listeners.

Dependencies point inward: `trigger -> api -> app -> domain`, with `infrastructure` implementing domain ports. `HexagonalArchitectureTest` (domain) and `AppLayerArchitectureTest` (app) enforce this. Do not weaken them to make code compile.

## Rules

- Only `SchemaUpgrader` changes an existing database. It refuses unknown schemas before writing; never re-enable `baseline-on-migrate`, `repair` or a configurable baseline version.
- Publish MQ messages through the transactional Outbox only, never directly inside a `@Transactional` business method.
- A schema change touches all four places listed in the root invariants. Run `python3 scripts/check-ai-chat-schema-sync.py` from the repo root afterwards.
- Never put secrets in `application*.yml`; reference environment variables.
- Dynamic configuration is validated by `ConfigValueRules` (server-side type plus per-key range) before it is saved, audited or published. Add a rule when adding a key.
- Admin calls to the AI service go through `AiAdminProxy`; failures carry a stable `errorCode` and never forward upstream bodies or addresses.
- Permanent deletion is paused. `AccountDeletionService` and `AdminUserFacadeImpl.purgeUser` validate the request and then throw `PurgeUnavailableException` (409, `PURGE_UNAVAILABLE`). Do not call `AccountPurgeService` from a request path, or add a configuration switch for it, until its cleanup checks pass. `DELETE /api/admin/v1/users/{id}` is a recoverable soft delete only.
- Admin account changes call `UserRepository.lockForAdminChange` before the first read and re-check the acting administrator inside the same transaction. Keep that order for any new change.
- The JWT filter reads the current status and role on every request and refuses a token whose role claim differs. A refresh issues the current role but never elevates to ADMIN: a promoted user signs in again. `expectedVersion` is optional on delete, role and status changes for older clients, which therefore have no stale-confirmation protection; restore and purge require it. Tokens carry no session version: after a demotion and a re-promotion, an unexpired earlier ADMIN token works again.
- Restart probes use `/api/actuator/health/liveness` (the process only). Readiness adds the database and schema checks; Redis or MQ outages must not restart the backend.
- Several replicas may start at once; startup initializers must tolerate losing that race.

## Verify

```bash
mvn test --batch-mode
```

CI also runs the OWASP dependency check (suppressions in `owasp-suppressions.xml`); add a suppression only with a written justification.
