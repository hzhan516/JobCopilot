# ai-service/AGENTS.md

Python 3.11, FastAPI, LiteLLM, RabbitMQ consumers, LightGBM. Root rules in [../AGENTS.md](../AGENTS.md) apply.

## Layout

- `app/main.py`: FastAPI API entry point. `app/worker_main.py`: worker entry point.
- `app/api/`: HTTP routers. `app/services/`: use cases. `app/domain/`: pure logic.
- `app/infrastructure/`: LiteLLM, Redis, MinIO, backend client adapters.
- `app/mq/` and `app/worker/`: RabbitMQ consumers and async jobs.
- `app/config.py`: settings from environment variables; fail fast on missing required values.
- `tests/` mirrors `app/`. `evals/` holds model evaluation assets.

## Rules

- Consumers must deduplicate by `requestId` and only apply chat results to a matching `PENDING` request.
- Keep message shapes in sync with `contracts/ai-chat/v1/`; `tests/test_chat_contract_fixtures.py` checks them.
- Use type hints on all public functions. No bare `except:` or swallowed exceptions.
- Do not call real LLM providers in tests; mock the LiteLLM adapter. Real-provider checks are manual, call-limited and need explicit approval.
- `llm_client` owns retries within the request deadline; pass `max_retries=0` to the provider SDK.
- Log through the root logger configured by `app/logging_setup.py`: below WARNING goes to stdout, the rest to stderr.
- Keep the real token usage of a provider call even when its reply cannot be parsed.
- Consumers register their work with the backend through `app/mq/work_guard.py` before running, and every model call with user data calls `ensure_still_permitted()` first. Without an answer the work waits; never assume permission.
- Consumers run under `app/mq/supervisor.py`, which reconnects forever. `/health/live` is the process, `/health/consumer` is the queue consumption; a broker outage must not fail liveness.
- All AI queues share `ai.dlq.queue`; retry by `x-death` origin and acknowledge only after the publish is confirmed (`app/mq/dlq_retry.py`). Its real-broker tests need `TEST_RABBITMQ_URL`.

## Verify

```bash
ruff check . && black --check . && pytest --timeout=60 -q
```
