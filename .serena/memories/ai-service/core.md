# AI Service Core (Python 3.11 / FastAPI / LiteLLM)

## Entrypoints & Layout (`ai-service/app/`)
- `main.py`: FastAPI app (`uvicorn app.main:app`) serving REST (`/health/live`, `/api/v1/embeddings`, admin `/admin/*`) and running workflow MQ consumers.
- `worker_main.py`: separate worker process (`python -m app.worker_main`) for feedback ingestion and scheduled LightGBM retraining. Shares the same Docker image as `ai-service`.
- `config.py`: single source for env vars (LiteLLM model names, `LLM_EMBEDDING_MODEL_DIMENSION`, timeouts/deadlines, RabbitMQ/Redis/MinIO/backend URLs, attachment host/size limits).
- `schemas.py`: Pydantic v2 request/response models.
- `api/`: REST routers, `admin_router.py`, `model_manager.py` (LightGBM loader).
- `services/`: `llm_client.py` (LiteLLM gateway), resume/job parsers, embedding, ranking, conversation orchestration.
- `mq/consumer.py` + `worker/consumers/`: RabbitMQ consumers (`feedback.py`, `rabbitmq_setup.py`).
- `infrastructure/`: `InternalApiClient` (calls backend with `X-Internal-API-Key`), Redis client, MinIO (boto3) client.

## Messaging Topology (mirrors backend)
- Exchange `ai.direct.exchange`; DLQ `ai.dlq.queue` via `ai.dlx.exchange`.
- Consumes `ai.queue.{job.parse,resume.parse,conversation,conversation.compact,job.rank}`; worker also consumes `ai.queue.feedback`.
- Publishes results to `backend.queue.{job.parse,resume.parse,conversation,conversation.compact,job.rank}`.
- Uses `pika` (blocking AMQP) rather than `aio-pika`.

## Incremental Training Loop
- User feedback (CLICK/APPLY/REJECT) buffered in Redis list `ai:feedback:buffer`.
- `IncrementalTrainer` runs daily 02:00 UTC under Redis lock `ai:model:retrain:lock` when samples >= `MIN_SAMPLES_FOR_RETRAIN`; fetches baseline features from backend `GET /api/internal/ai/baseline-features`.
- Uploads trained LightGBM artifact to MinIO (`MINIO_MODEL_BUCKET`, default `ai-models`) and publishes Redis Pub/Sub `ai.model.reload`; API `ModelManager` hot-reloads the model (heuristic fallback if absent).

## Testing
- `pytest.ini`: `pythonpath=.`, `testpaths=tests`, `timeout=60`.
- Markers: `manual` (real credentials/network), `integration` (external services), `asyncio` (`pytest-asyncio`).
- `requirements.txt` uses `--extra-index-url https://download.pytorch.org/whl/cpu` for CPU-only PyTorch wheels.
