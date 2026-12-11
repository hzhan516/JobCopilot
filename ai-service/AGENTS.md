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
- Do not call real LLM providers in tests; mock the LiteLLM adapter.

## Verify

```bash
ruff check . && black --check . && pytest --timeout=60 -q
```
