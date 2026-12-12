"""
JobCopilot - Python AI service entry point.
JobCopilot AI service entry point, responsible for task scheduling, HTTP APIs, and MQ consumer lifecycle management.
"""

import asyncio
import logging
import os
from contextlib import asynccontextmanager, suppress

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse

from app.config import (
    LOG_LEVEL,
    LLM_EMBEDDING_MODEL,
    INTERNAL_API_KEY,
    ENV,
    EMBEDDING_MAX_BATCH_SIZE,
    EMBEDDING_MAX_TEXT_LENGTH,
    AI_PROVIDER_PROBE_INTERVAL_SECONDS,
)
from app.mq.consumer import create_connection, setup_all_queues, start_all_consumers
from app.mq.supervisor import ConsumerSupervisor

from app.schemas import (
    EmbeddingRequest,
    EmbeddingResponse,
    JobMatchRequest,
    JobMatchResponse,
    SuitabilityRequest,
    SuitabilityResponse,
)

from app.services.job_matching_service import find_job_matches
from app.services.suitability_service import evaluate_suitability_with_vertex
from app.services.vector_service import generate_embedding
from app.services.provider_readiness import provider_readiness

try:
    from app.__version__ import __version__
except ImportError:
    __version__ = "dev"


def resolve_app_version() -> str:
    """Resolve the runtime version, preferring an explicit image/runtime override."""
    return os.getenv("APP_VERSION", __version__)


APP_VERSION = resolve_app_version()

logging.basicConfig(
    level=getattr(logging, LOG_LEVEL.upper(), logging.INFO),
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)

logger = logging.getLogger(__name__)

from app.api.model_manager import model_manager  # noqa: E402


@asynccontextmanager
async def lifespan(app: FastAPI):
    consumer.start()
    await model_manager.load_latest()
    reload_task = asyncio.create_task(model_manager.watch_for_reloads())
    provider_probe_task = asyncio.create_task(_provider_probe_loop())
    yield
    # Shutdown / 优雅关闭
    logger.info("Shutting down MQ consumers...")
    reload_task.cancel()
    provider_probe_task.cancel()
    with suppress(asyncio.CancelledError):
        await provider_probe_task
    await asyncio.to_thread(consumer.stop)
    logger.info("MQ consumers shut down.")


app = FastAPI(
    title="JobCopilot AI Service",
    description="AI service for scraping, parsing, and job processing.",
    version=APP_VERSION,
    lifespan=lifespan,
)

# Register admin router / 注册管理路由
from app.api.admin_router import router as admin_router  # noqa: E402

app.include_router(admin_router)


# ---------------------------------------------------------------------------
# Internal API Key Middleware (Defense in Depth)
# 内部 API Key 中间件 —— 纵深防御，防止 AI 服务被外部直接访问。
# ---------------------------------------------------------------------------

# Whitelist paths that must remain accessible without authentication (health, docs).
# 以下路径免鉴权，确保探针和文档端点始终可访问。
_SKIP_AUTH_PATHS = {
    "/health",
    "/health/live",
    "/health/ready",
    "/health/consumer",
    "/",
    "/docs",
    "/openapi.json",
    "/redoc",
}


@app.middleware("http")
async def internal_api_key_middleware(request: Request, call_next):
    """Validate X-Internal-API-Key header for all inbound HTTP requests.
    Skipped when ENV=dev (local development) or path is whitelisted.
    对所有入站 HTTP 请求校验 X-Internal-API-Key header。
    开发环境或白名单路径跳过检查。"""
    if ENV != "dev" and request.url.path not in _SKIP_AUTH_PATHS:
        provided = request.headers.get("X-Internal-API-Key", "")
        if provided != INTERNAL_API_KEY:
            logger.warning(
                "Unauthorized request: path=%s, remote=%s, header_present=%s",
                request.url.path,
                request.client.host if request.client else "unknown",
                bool(provided),
            )
            return JSONResponse(
                status_code=401,
                content={"detail": "Unauthorized: invalid or missing internal API key"},
            )
    return await call_next(request)


def _open_consumer_channel() -> tuple:
    connection = create_connection()
    channel = connection.channel()
    setup_all_queues(channel)
    return connection, channel


def _consume(channel) -> None:
    # A consumer the broker cancels (deleted queue) must re-declare and re-register.
    channel.add_on_cancel_callback(lambda _: channel.stop_consuming())
    start_all_consumers(channel)


consumer = ConsumerSupervisor(_open_consumer_channel, _consume)


@app.get("/")
async def root():
    return {
        "service": "jobcopilot-ai-service",
        "version": APP_VERSION,
        "status": "running",
    }


@app.get("/health")
async def health_check():
    """Backward-compatible readiness endpoint."""
    snapshot = provider_readiness.snapshot()
    ready = consumer.connected and snapshot.ready
    if not ready:
        return JSONResponse(
            status_code=503,
            content={
                "status": "degraded",
                "mq_connected": consumer.connected,
                "provider": provider_readiness.public_status(),
            },
        )
    return {
        "status": "healthy",
        "mq_connected": True,
        "provider": provider_readiness.public_status(),
    }


@app.get("/health/live")
async def liveness():
    # A broker outage is retried in-process; only a dead consumer thread needs a restart.
    if consumer.started and not consumer.alive():
        return JSONResponse(status_code=503, content={"status": "consumer_dead"})
    return {"status": "alive", "service": "jobcopilot-ai-service"}


@app.get("/health/consumer")
async def consumer_health():
    """Whether this instance is registered on its queues, apart from HTTP readiness."""
    body = {
        "consuming": consumer.connected,
        "thread_alive": consumer.alive(),
        "error": consumer.last_error,
    }
    healthy = consumer.connected and consumer.alive()
    return JSONResponse(status_code=200 if healthy else 503, content=body)


@app.get("/health/ready")
async def readiness():
    return await health_check()


@app.get("/api/status")
async def status():
    snapshot = provider_readiness.snapshot()
    return {
        "service": "AI Service",
        "features": [
            "resume_parse",
            "embedding_generation",
            "job_matching",
            "chat_processing",
        ],
        "ready": consumer.connected and snapshot.ready,
        "mqConnected": consumer.connected,
        "chat": provider_readiness.public_status(),
    }


async def _provider_probe_loop() -> None:
    while True:
        await asyncio.to_thread(provider_readiness.probe)
        await asyncio.sleep(AI_PROVIDER_PROBE_INTERVAL_SECONDS)


@app.post("/api/v1/suitability", response_model=SuitabilityResponse)
def evaluate_suitability(request: SuitabilityRequest) -> SuitabilityResponse:
    return evaluate_suitability_with_vertex(request)


@app.post("/api/v1/match", response_model=JobMatchResponse)
def match_jobs(request: JobMatchRequest) -> JobMatchResponse:
    return find_job_matches(request)


@app.post("/api/v1/ai/embeddings", response_model=EmbeddingResponse)
def batch_embeddings(request: EmbeddingRequest) -> EmbeddingResponse:
    # Runtime guard — schema validation already enforces limits, but defense in depth.
    # 运行时守卫：schema 校验已生效，此处为纵深防御。

    if len(request.texts) > EMBEDDING_MAX_BATCH_SIZE:
        raise HTTPException(
            status_code=400,
            detail=f"Batch size exceeds maximum of {EMBEDDING_MAX_BATCH_SIZE}",
        )
    for i, text in enumerate(request.texts):
        if len(text) > EMBEDDING_MAX_TEXT_LENGTH:
            raise HTTPException(
                status_code=400,
                detail=f"Text at index {i} exceeds maximum length of {EMBEDDING_MAX_TEXT_LENGTH} characters",
            )

    if not request.texts:
        return EmbeddingResponse(
            embeddings=[],
            modelUsed=LLM_EMBEDDING_MODEL,
            count=0,
        )

    embeddings: list[list[float]] = []
    failed_indices: list[int] = []
    for index, text in enumerate(request.texts):
        try:
            embeddings.append(generate_embedding(text))
        except Exception:
            logger.exception(
                "Embedding failed for input index=%d, length=%d", index, len(text)
            )
            failed_indices.append(index)

    if not embeddings:
        raise HTTPException(
            status_code=502,
            detail={
                "message": "Failed to generate embeddings for all inputs",
                "failedIndices": failed_indices,
                "errorCount": len(failed_indices),
                "modelUsed": request.model or LLM_EMBEDDING_MODEL,
            },
        )

    return EmbeddingResponse(
        embeddings=embeddings,
        modelUsed=request.model or LLM_EMBEDDING_MODEL,
        count=len(embeddings),
        failedIndices=failed_indices,
        errorCount=len(failed_indices),
    )


if __name__ == "__main__":
    consumer.start()

    import uvicorn

    uvicorn.run(app, host="0.0.0.0", port=8000)
