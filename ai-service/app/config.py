import os
from pathlib import Path

ENV = os.getenv("ENV", "dev")

RABBITMQ_HOST = os.getenv("RABBITMQ_HOST", "localhost")
RABBITMQ_PORT = int(os.getenv("RABBITMQ_PORT", "5672"))
RABBITMQ_USERNAME = os.getenv("RABBITMQ_USERNAME", "")
RABBITMQ_PASSWORD = os.getenv("RABBITMQ_PASSWORD", "")

AI_DIRECT_EXCHANGE = "ai.direct.exchange"
AI_DLX_EXCHANGE = "ai.dlx.exchange"
AI_DLQ_QUEUE = "ai.dlq.queue"
AI_DLQ_ROUTING_KEY = "dlq.routing.key"

JOB_PARSE_REQUEST_QUEUE = "ai.queue.job.parse"
JOB_PARSE_RESULT_QUEUE = "backend.queue.job.parse"
JOB_PARSE_REQUEST_ROUTING_KEY = "ai.req.job.parse"
JOB_PARSE_RESULT_ROUTING_KEY = "backend.res.job.parse"

RESUME_PARSE_REQUEST_QUEUE = "ai.queue.resume.parse"
RESUME_PARSE_RESULT_QUEUE = "backend.queue.resume.parse"
RESUME_PARSE_REQUEST_ROUTING_KEY = "ai.req.resume.parse"
RESUME_PARSE_RESULT_ROUTING_KEY = "backend.res.resume.parse"

CONVERSATION_REQUEST_QUEUE = "ai.queue.conversation"
CONVERSATION_RESULT_QUEUE = "backend.queue.conversation"
CONVERSATION_REQUEST_ROUTING_KEY = "ai.req.conversation"
CONVERSATION_RESULT_ROUTING_KEY = "backend.res.conversation"

CONVERSATION_COMPACT_REQUEST_QUEUE = "ai.queue.conversation.compact"
CONVERSATION_COMPACT_RESULT_QUEUE = "backend.queue.conversation.compact"
CONVERSATION_COMPACT_REQUEST_ROUTING_KEY = "ai.req.conversation.compact"
CONVERSATION_COMPACT_RESULT_ROUTING_KEY = "backend.res.conversation.compact"

JOB_RANK_REQUEST_QUEUE = "ai.queue.job.rank"
JOB_RANK_RESULT_QUEUE = "backend.queue.job.rank"
JOB_RANK_REQUEST_ROUTING_KEY = "ai.req.job.rank"
JOB_RANK_RESULT_ROUTING_KEY = "backend.res.job.rank"

LOG_LEVEL = os.getenv("LOG_LEVEL", "INFO")

VERTEX_PROJECT_ID = os.getenv("VERTEX_PROJECT_ID", "jobcopilot-ai-service")
VERTEX_LOCATION = os.getenv("VERTEX_LOCATION", "global")
VERTEX_CREDENTIALS = os.getenv("VERTEX_CREDENTIALS")

# LiteLLM requires these exact environment variables to route requests to Vertex AI.
# LiteLLM 依赖这些特定的环境变量完成 Vertex AI 请求路由。
os.environ["VERTEXAI_PROJECT"] = VERTEX_PROJECT_ID
os.environ["VERTEX_PROJECT"] = VERTEX_PROJECT_ID
os.environ["VERTEX_LOCATION"] = VERTEX_LOCATION

if VERTEX_CREDENTIALS:
    creds_path = Path(VERTEX_CREDENTIALS)

    # When running inside Docker, relative paths may not resolve from CWD.
    # Fall back to the project root (parent of ai-service/) to keep credentials portable.
    # Docker 内运行时相对路径可能无法从当前工作目录解析，因此以项目根目录为基准进行二次查找，保证凭据路径可移植。
    if not creds_path.is_file() and not creds_path.is_absolute():
        project_root = Path(__file__).resolve().parent.parent.parent
        alt_path = project_root / creds_path
        if alt_path.is_file():
            creds_path = alt_path

    if creds_path.is_file():
        creds_content = creds_path.read_text()
        os.environ["VERTEX_CREDENTIALS"] = creds_content
        os.environ["GOOGLE_APPLICATION_CREDENTIALS"] = str(creds_path)
    else:
        # Support raw JSON string for environments without a mounted file.
        # 无文件挂载的环境支持直接传入 JSON 字符串作为凭据。
        os.environ["VERTEX_CREDENTIALS"] = VERTEX_CREDENTIALS

LLM_TEXT_MODEL = os.getenv("LLM_TEXT_MODEL", "gemini/gemini-2.5-flash")
LLM_VISION_MODEL = os.getenv("LLM_VISION_MODEL", "gemini/gemini-2.5-flash")
LLM_EMBEDDING_MODEL = os.getenv("LLM_EMBEDDING_MODEL", "gemini/gemini-embedding-001")
LLM_EMBEDDING_MODEL_DIMENSION = int(
    os.getenv("LLM_EMBEDDING_MODEL_DIMENSION")
    or os.getenv("EMBEDDING_OUTPUT_DIMENSION")
    or "1536"
)

LLM_TEMPERATURE = float(os.getenv("LLM_TEMPERATURE", "0.1"))
LLM_REQUEST_TIMEOUT_SECONDS = float(os.getenv("LLM_REQUEST_TIMEOUT_SECONDS", "40"))
LLM_MAX_TOKENS = int(os.getenv("LLM_MAX_TOKENS", "8192"))
LLM_MAX_ATTEMPTS = max(1, int(os.getenv("LLM_MAX_ATTEMPTS", "3")))
AI_REQUEST_DEADLINE_SECONDS = float(os.getenv("AI_REQUEST_DEADLINE_SECONDS", "90"))
AI_PROVIDER_PROBE_ENABLED = os.getenv("AI_PROVIDER_PROBE_ENABLED", "true").lower() in {
    "1",
    "true",
    "yes",
    "on",
}
AI_PROVIDER_PROBE_INTERVAL_SECONDS = max(
    60, int(os.getenv("AI_PROVIDER_PROBE_INTERVAL_SECONDS", "300"))
)
AI_PROVIDER_PROBE_TIMEOUT_SECONDS = float(
    os.getenv("AI_PROVIDER_PROBE_TIMEOUT_SECONDS", "15")
)
CHAT_STRUCTURED_OUTPUT_ENABLED = os.getenv(
    "CHAT_STRUCTURED_OUTPUT_ENABLED", "true"
).lower() in {"1", "true", "yes", "on"}
CHAT_PROMPT_MAX_CHARS = max(12000, int(os.getenv("CHAT_PROMPT_MAX_CHARS", "60000")))
CHAT_CURRENT_MESSAGE_MAX_CHARS = max(
    1000, int(os.getenv("CHAT_CURRENT_MESSAGE_MAX_CHARS", "12000"))
)
CHAT_RESUME_MAX_CHARS = max(4000, int(os.getenv("CHAT_RESUME_MAX_CHARS", "24000")))
CHAT_PRIMARY_JOB_MAX_CHARS = max(
    3000, int(os.getenv("CHAT_PRIMARY_JOB_MAX_CHARS", "16000"))
)
CHAT_ATTACHMENTS_MAX_CHARS = max(
    2000, int(os.getenv("CHAT_ATTACHMENTS_MAX_CHARS", "12000"))
)

BACKEND_SERVICE_URL = os.getenv("BACKEND_SERVICE_URL", "http://backend:8080")
BACKEND_QUERY_TIMEOUT = float(os.getenv("BACKEND_QUERY_TIMEOUT", "5"))
BACKEND_BATCH_UPSERT_TIMEOUT = float(os.getenv("BACKEND_BATCH_UPSERT_TIMEOUT", "30"))

# Redis
REDIS_HOST = os.getenv("REDIS_HOST", "redis")
REDIS_PORT = int(os.getenv("REDIS_PORT", "6379"))
REDIS_PASSWORD = os.getenv("REDIS_PASSWORD", "")
REDIS_KEY_PREFIX = os.getenv("AI_REDIS_KEY_PREFIX", "ai:")

# MinIO for Model Registry
MINIO_ENDPOINT = os.getenv("MINIO_ENDPOINT")
# Upper bounds (seconds) for the readiness probe the backend monitoring page relies on.
MINIO_PROBE_TIMEOUT_SECONDS = float(os.getenv("MINIO_PROBE_TIMEOUT_SECONDS", "3"))
MINIO_PROBE_CONNECT_TIMEOUT_SECONDS = float(
    os.getenv("MINIO_PROBE_CONNECT_TIMEOUT_SECONDS", "2")
)
MINIO_ACCESS_KEY = os.getenv("MINIO_ACCESS_KEY")
MINIO_SECRET_KEY = os.getenv("MINIO_SECRET_KEY")
MINIO_MODEL_BUCKET = os.getenv("MINIO_MODEL_BUCKET", "ai-models")
AI_ATTACHMENT_ALLOWED_HOSTS = {
    host.strip().lower()
    for host in os.getenv("AI_ATTACHMENT_ALLOWED_HOSTS", "minio").split(",")
    if host.strip()
}
AI_ATTACHMENT_MAX_BYTES = max(
    1024, int(os.getenv("AI_ATTACHMENT_MAX_BYTES", str(10 * 1024 * 1024)))
)

if ENV != "dev" and (
    not MINIO_ENDPOINT or not MINIO_ACCESS_KEY or not MINIO_SECRET_KEY
):
    raise RuntimeError(
        "MINIO_ENDPOINT, MINIO_ACCESS_KEY and MINIO_SECRET_KEY are required in non-dev environments"
    )

# Internal API Auth — mandatory in non-dev environments
# 内部 API Key：开发环境可省略，生产环境强制要求，防止 AI 服务端点被外部直接访问。
INTERNAL_API_KEY = os.getenv("INTERNAL_API_KEY")
if ENV != "dev" and not INTERNAL_API_KEY:
    raise RuntimeError(
        "INTERNAL_API_KEY environment variable is required in non-dev environments"
    )

if ENV != "dev" and (not RABBITMQ_USERNAME or not RABBITMQ_PASSWORD):
    raise RuntimeError(
        "RABBITMQ_USERNAME and RABBITMQ_PASSWORD are required in non-dev environments"
    )

# Embedding rate limits
# Embedding 限流配置：防止单请求耗尽 LLM 额度或导致 OOM。
EMBEDDING_MAX_BATCH_SIZE = int(os.getenv("EMBEDDING_MAX_BATCH_SIZE", "32"))
EMBEDDING_MAX_TEXT_LENGTH = int(os.getenv("EMBEDDING_MAX_TEXT_LENGTH", "100000"))

# Model Training Settings
RETRAIN_INTERVAL_HOURS = int(os.getenv("RETRAIN_INTERVAL_HOURS", "24"))
MIN_SAMPLES_FOR_RETRAIN = int(os.getenv("MIN_SAMPLES_FOR_RETRAIN", "10"))

# User Feedback Queue
FEEDBACK_REQUEST_QUEUE = "ai.queue.feedback"
FEEDBACK_REQUEST_ROUTING_KEY = "ai.req.feedback"
