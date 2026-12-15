# Backend Core (Java / Spring Boot)

## Maven Modules & Packages
- Reactor order: `types` -> `domain` -> `api` -> `infrastructure` -> `trigger` -> `app` (`backend/pom.xml`).
- Maven coordinates `io.jobcopilot:*:0.1.0`, but Java base packages are `io.jobcopilot.resumeassistant.*`:
  - `types` -> `.types`; `domain` -> `.domain.<context>.{entity,valueobject,repository,port,service,...}`
  - `api` -> `.api.<context>.{facade,dto.request,dto.response}`
  - `infrastructure` -> `.infrastructure.{persistence,messaging,cache,lock,storage,security,rest,embedding,...}`
  - `trigger` -> `.trigger.http.controller.<context>`, `.trigger.http.security`, `.trigger.listener.ai`
  - `app` -> `.application.<context>.{service,facade,...}` and `.app.config`; entry `Application.java`.
- Bounded contexts: `resume`, `job`, `embedding`, `matching`, `conversation`, `tracking`, `user`, `shared` (Outbox, FileStorage), `admin`.

## Runtime & Web Conventions
- `server.servlet.context-path: /api`: controllers use `/v1/...` (external `/api/v1/...`); health at `/api/actuator/health`; public version at `/api/v1/version`.
- Security: JWT HS256 (`JWT_SECRET`), Google OAuth2, slider CAPTCHA (Redis state), admin RBAC routes `/api/admin/v1/**`.
- Internal AI callbacks (`/api/internal/ai/**`, e.g. baseline features, batch vector upsert) validate `X-Internal-API-Key`.

## Database & Flyway Quirk
- `dev` profile disables Flyway (`SPRING_FLYWAY_ENABLED:false`). Fresh Compose DBs initialize via `db/init.sql` + `init-db.sh`; existing dev volumes are upgraded by the one-shot Compose `db-migrate` service which applies ONLY `V12__dynamic_config.sql`, `V25__chat_context_compaction.sql`, `V26__ai_chat_request_state_and_outbox_retry.sql` (historical duplicate V11/V12 IDs prevent full Flyway repair in dev).
- `prod` profile enables Flyway (`classpath:db/migration`) and sets `spring.jpa.hibernate.ddl-auto: validate`.

## Messaging & Outbox
- Exchange `ai.direct.exchange`; DLQ `ai.dlq.queue` via `ai.dlx.exchange`; RabbitMQ max message size 10 MB.
- Publishes `ai.queue.{job.parse,resume.parse,conversation,conversation.compact,job.rank,feedback}` via Outbox; consumes `backend.queue.{job.parse,resume.parse,conversation,conversation.compact,job.rank}` in `AiResultMessageListener`.
- `OutboxRelayScheduler` polls `PENDING` rows every 2s, delivers in per-message `REQUIRES_NEW` tx; `OutboxCleanupScheduler` purges `SENT` >7d at 03:00. ShedLock (Redis) guards scheduled jobs across instances.

## Testing
- Domain tests: plain JUnit 5 + AssertJ (no Spring). App tests: Mockito on ports. Infra: `@DataJpaTest`/Testcontainers. ArchUnit rules in `app/src/test/.../architecture/` (`AppLayerArchitectureTest` currently excluded in CI).
- JaCoCo `verify` enforces >=60% instruction/line and >=40% branch.
