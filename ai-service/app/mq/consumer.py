import asyncio
import json
import logging
import concurrent.futures
import os
import threading
import uuid

import pika

from app.mq import work_guard
from app.config import (
    AI_DIRECT_EXCHANGE,
    AI_DLX_EXCHANGE,
    AI_DLQ_QUEUE,
    AI_DLQ_ROUTING_KEY,
    CONVERSATION_COMPACT_REQUEST_QUEUE,
    CONVERSATION_COMPACT_REQUEST_ROUTING_KEY,
    CONVERSATION_COMPACT_RESULT_QUEUE,
    CONVERSATION_COMPACT_RESULT_ROUTING_KEY,
    CONVERSATION_REQUEST_QUEUE,
    CONVERSATION_REQUEST_ROUTING_KEY,
    CONVERSATION_RESULT_QUEUE,
    CONVERSATION_RESULT_ROUTING_KEY,
    JOB_RANK_REQUEST_QUEUE,
    JOB_RANK_REQUEST_ROUTING_KEY,
    JOB_RANK_RESULT_QUEUE,
    JOB_RANK_RESULT_ROUTING_KEY,
    JOB_PARSE_REQUEST_QUEUE,
    JOB_PARSE_REQUEST_ROUTING_KEY,
    JOB_PARSE_RESULT_QUEUE,
    JOB_PARSE_RESULT_ROUTING_KEY,
    RESUME_PARSE_REQUEST_QUEUE,
    RESUME_PARSE_REQUEST_ROUTING_KEY,
    RESUME_PARSE_RESULT_QUEUE,
    RESUME_PARSE_RESULT_ROUTING_KEY,
    RABBITMQ_HOST,
    RABBITMQ_PASSWORD,
    RABBITMQ_PORT,
    RABBITMQ_USERNAME,
)

from app.mq.publisher import publish_ai_result
from app.schemas import (
    AiResultEvent,
    ConversationCompactCommand,
    ConversationRequestCommand,
    JobRankCommand,
    JobParseCommand,
    ResumeParseCommand,
    JobRankResultData,
)

from app.services.compaction_service import process_compaction
from app.services.conversation_service import process_conversation
from app.services.job_rank_service import rank_jobs
from app.services.job_orchestrator import process_job
from app.services.resume_orchestrator import process_resume

logger = logging.getLogger(__name__)

MQ_WORKER_THREADS = int(os.getenv("MQ_WORKER_THREADS", "4"))
MQ_RESULT_PUBLISH_MAX_ATTEMPTS = int(os.getenv("MQ_RESULT_PUBLISH_MAX_ATTEMPTS", "3"))
_executor = concurrent.futures.ThreadPoolExecutor(
    max_workers=MQ_WORKER_THREADS, thread_name_prefix="MqWorker"
)
_result_cache: dict[str, AiResultEvent] = {}
_publish_attempts: dict[str, int] = {}
_cache_lock = threading.Lock()

JOB_PARSE_FAILED_MESSAGE = (
    "AI service failed while parsing the job posting. Please try again."
)
RESUME_PARSE_FAILED_MESSAGE = (
    "AI service failed while parsing the resume. Please try again."
)
JOB_RANK_FAILED_MESSAGE = "AI service failed while ranking jobs. Please try again."
ERROR_RATE_LIMITED = "RATE_LIMITED"
ERROR_UPSTREAM_TIMEOUT = "UPSTREAM_TIMEOUT"
ERROR_UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE"
ERROR_INVALID_MODEL_RESPONSE = "INVALID_MODEL_RESPONSE"
ERROR_PROVIDER_AUTH = "PROVIDER_AUTH"
ERROR_MODEL_NOT_FOUND = "MODEL_NOT_FOUND"
ERROR_PROMPT_TOO_LARGE = "PROMPT_TOO_LARGE"
ERROR_UNKNOWN = "UNKNOWN"

# Dead-letter queue arguments: failed messages are routed to the DLX for later inspection.
# 死信队列参数：处理失败的消息转发到 DLX，便于后续人工排查与重试。
QUEUE_ARGUMENTS = {
    "x-dead-letter-exchange": AI_DLX_EXCHANGE,
    "x-dead-letter-routing-key": AI_DLQ_ROUTING_KEY,
}


def declare_queue(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    queue: str,
) -> None:
    channel.queue_declare(queue=queue, durable=True, arguments=QUEUE_ARGUMENTS)


def create_connection() -> pika.BlockingConnection:
    """Create a blocking RabbitMQ connection with configured credentials and heartbeat.
    建立阻塞式 RabbitMQ 连接：使用配置凭据并启用心跳，防止长时间空闲被服务端断开。"""
    credentials = pika.PlainCredentials(RABBITMQ_USERNAME, RABBITMQ_PASSWORD)
    parameters = pika.ConnectionParameters(
        host=RABBITMQ_HOST,
        port=RABBITMQ_PORT,
        credentials=credentials,
        heartbeat=60,
        blocked_connection_timeout=300,
    )
    return pika.BlockingConnection(parameters)


def setup_all_queues(
    channel: pika.adapters.blocking_connection.BlockingChannel,
) -> None:
    """Declare exchanges, queues, and bindings for all AI workflow routes.
    声明全部交换器、队列及绑定关系：保证 MQ 拓扑在启动时即就绪，避免运行时动态创建导致的消息丢失。"""
    channel.exchange_declare(
        exchange=AI_DIRECT_EXCHANGE,
        exchange_type="direct",
        durable=True,
    )
    channel.exchange_declare(
        exchange=AI_DLX_EXCHANGE,
        exchange_type="direct",
        durable=True,
    )
    channel.queue_declare(queue=AI_DLQ_QUEUE, durable=True)
    channel.queue_bind(
        exchange=AI_DLX_EXCHANGE,
        queue=AI_DLQ_QUEUE,
        routing_key=AI_DLQ_ROUTING_KEY,
    )

    declare_queue(channel, JOB_PARSE_REQUEST_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=JOB_PARSE_REQUEST_QUEUE,
        routing_key=JOB_PARSE_REQUEST_ROUTING_KEY,
    )
    declare_queue(channel, JOB_PARSE_RESULT_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=JOB_PARSE_RESULT_QUEUE,
        routing_key=JOB_PARSE_RESULT_ROUTING_KEY,
    )

    declare_queue(channel, RESUME_PARSE_REQUEST_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=RESUME_PARSE_REQUEST_QUEUE,
        routing_key=RESUME_PARSE_REQUEST_ROUTING_KEY,
    )
    declare_queue(channel, RESUME_PARSE_RESULT_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=RESUME_PARSE_RESULT_QUEUE,
        routing_key=RESUME_PARSE_RESULT_ROUTING_KEY,
    )

    declare_queue(channel, CONVERSATION_REQUEST_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=CONVERSATION_REQUEST_QUEUE,
        routing_key=CONVERSATION_REQUEST_ROUTING_KEY,
    )
    declare_queue(channel, CONVERSATION_RESULT_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=CONVERSATION_RESULT_QUEUE,
        routing_key=CONVERSATION_RESULT_ROUTING_KEY,
    )

    declare_queue(channel, JOB_RANK_REQUEST_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=JOB_RANK_REQUEST_QUEUE,
        routing_key=JOB_RANK_REQUEST_ROUTING_KEY,
    )
    declare_queue(channel, JOB_RANK_RESULT_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=JOB_RANK_RESULT_QUEUE,
        routing_key=JOB_RANK_RESULT_ROUTING_KEY,
    )

    declare_queue(channel, CONVERSATION_COMPACT_REQUEST_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=CONVERSATION_COMPACT_REQUEST_QUEUE,
        routing_key=CONVERSATION_COMPACT_REQUEST_ROUTING_KEY,
    )
    declare_queue(channel, CONVERSATION_COMPACT_RESULT_QUEUE)
    channel.queue_bind(
        exchange=AI_DIRECT_EXCHANGE,
        queue=CONVERSATION_COMPACT_RESULT_QUEUE,
        routing_key=CONVERSATION_COMPACT_RESULT_ROUTING_KEY,
    )


def parse_job_command(body: bytes) -> JobParseCommand:
    payload = json.loads(body.decode("utf-8"))
    return JobParseCommand.model_validate(payload)


def parse_resume_command(body: bytes) -> ResumeParseCommand:
    payload = json.loads(body.decode("utf-8"))
    return ResumeParseCommand.model_validate(payload)


def parse_conversation_command(body: bytes) -> ConversationRequestCommand:
    payload = json.loads(body.decode("utf-8"))
    return ConversationRequestCommand.model_validate(payload)


def parse_compact_command(body: bytes) -> ConversationCompactCommand:
    payload = json.loads(body.decode("utf-8"))
    return ConversationCompactCommand.model_validate(payload)


def parse_job_rank_command(body: bytes) -> JobRankCommand:
    payload = json.loads(body.decode("utf-8"))
    return JobRankCommand.model_validate(payload)


def build_failed_event(
    reference_id: str,
    event_type: str,
    error_message: str,
    event_entity_type: str | None = None,
) -> AiResultEvent:
    return AiResultEvent(
        referenceId=reference_id,
        type=event_type,
        status="FAILED",
        data=None,
        errorMessage=error_message,
        eventType=event_entity_type,
    )


def classify_ai_error(exc: Exception) -> str:
    cursor: BaseException | None = exc
    while cursor is not None:
        name = cursor.__class__.__name__.lower()
        message = str(cursor).lower()
        if (
            "ratelimit" in name
            or "rate limit" in message
            or "429" in message
            or "resource_exhausted" in message
        ):
            return ERROR_RATE_LIMITED
        if (
            "authentication" in name
            or "permissiondenied" in name
            or "401" in message
            or "403" in message
        ):
            return ERROR_PROVIDER_AUTH
        if (
            "notfound" in name
            or "model_not_found" in message
            or "model not found" in message
        ):
            return ERROR_MODEL_NOT_FOUND
        if "timeout" in name or "timeout" in message or "timed out" in message:
            return ERROR_UPSTREAM_TIMEOUT
        if (
            "contextwindow" in name
            or "prompt too large" in message
            or "context length" in message
        ):
            return ERROR_PROMPT_TOO_LARGE
        if (
            "json" in name
            or "invalid_model_response" in message
            or "must be an object" in message
        ):
            return ERROR_INVALID_MODEL_RESPONSE
        if (
            "503" in message
            or "502" in message
            or "500" in message
            or "unavailable" in message
        ):
            return ERROR_UPSTREAM_UNAVAILABLE
        cursor = cursor.__cause__ or cursor.__context__
    return ERROR_UNKNOWN


def handle_job_message(
    body: bytes,
) -> AiResultEvent:
    command = parse_job_command(body)

    try:
        result = process_job(command)
    except Exception:
        logger.exception("Job processing failed: job_id=%s", command.job_id)
        result = build_failed_event(
            reference_id=command.job_id,
            event_type="JOB_PARSE",
            error_message=JOB_PARSE_FAILED_MESSAGE,
            event_entity_type="JOB",
        )

    return result


def handle_resume_message(
    body: bytes,
) -> AiResultEvent:
    command = parse_resume_command(body)
    try:
        result = process_resume(command)
    except Exception:
        logger.exception("Resume processing failed: resume_id=%s", command.resume_id)
        result = build_failed_event(
            reference_id=command.resume_id,
            event_type="RESUME_PARSE",
            error_message=RESUME_PARSE_FAILED_MESSAGE,
            event_entity_type=None,
        )

    return result


def handle_conversation_message(
    body: bytes,
) -> AiResultEvent:
    command = parse_conversation_command(body)
    cache_key = command.request_id
    with _cache_lock:
        cached_result = _result_cache.get(cache_key) if cache_key else None
    if cached_result is not None:
        logger.info("Reusing cached conversation result: request_id=%s", cache_key)
        return cached_result

    try:
        result = process_conversation(command)
    except Exception as exc:
        logger.exception(
            "Conversation processing failed: conversation_id=%s",
            command.conversation_id,
        )
        error_code = classify_ai_error(exc)
        result = AiResultEvent(
            referenceId=command.conversation_id,
            type="CONVERSATION_REPLY",
            status="FAILED",
            data={
                "requestId": command.request_id,
                "locale": command.locale,
                "errorCode": error_code,
            },
            errorMessage=error_code,
            eventType=None,
            schemaVersion=max(command.schema_version, 1),
            eventId=str(uuid.uuid4()),
            requestId=command.request_id,
        )
    if cache_key:
        with _cache_lock:
            _result_cache[cache_key] = result
    return result


def handle_compact_message(
    body: bytes,
) -> AiResultEvent:
    command = parse_compact_command(body)
    cache_key = command.request_id
    with _cache_lock:
        cached_result = _result_cache.get(cache_key)
    if cached_result is not None:
        logger.info("Reusing cached compaction result: request_id=%s", cache_key)
        return cached_result
    try:
        result = process_compaction(command)
    except Exception:
        logger.exception(
            "Compaction processing failed: conversation_id=%s",
            command.conversation_id,
        )
        result = AiResultEvent(
            referenceId=command.conversation_id,
            type="CONVERSATION_COMPACTED",
            status="FAILED",
            data=None,
            errorMessage="Compaction service error",
            eventType=None,
            schemaVersion=max(command.schema_version, 1),
            eventId=str(uuid.uuid4()),
            requestId=command.request_id,
        )
    with _cache_lock:
        _result_cache[cache_key] = result
    return result


def handle_job_rank_message(
    body: bytes,
) -> AiResultEvent:
    command = parse_job_rank_command(body)

    try:
        result = asyncio.run(rank_jobs(command))
        return AiResultEvent(
            referenceId=command.match_id,
            type="JOB_RANK",
            status="COMPLETED",
            data=JobRankResultData(
                rankTimeMs=result.rank_time_ms,
                rankedResults=[
                    item.model_dump(by_alias=True) for item in result.ranked_results
                ],
            ),
            errorMessage=None,
            eventType=None,
        )
    except Exception:
        logger.exception("Job rank processing failed: match_id=%s", command.match_id)
        return AiResultEvent(
            referenceId=command.match_id,
            type="JOB_RANK",
            status="FAILED",
            data=JobRankResultData(
                rankTimeMs=0,
                rankedResults=[],
            ),
            errorMessage=JOB_RANK_FAILED_MESSAGE,
            eventType=None,
        )


def _async_handler(wrapped_handler, log_message_metadata: bool = False):
    """Wrap MQ message handlers with ACK/NACK logic via thread-safe RabbitMQ callbacks.
    包装 MQ 消息处理器：业务逻辑在当前线程池执行，ACK/NACK 和 publish 通过 thread-safe 回调提交，
    避免在消费者线程中直接操作 channel 引发并发冲突。"""

    def wrapper(ch, method, properties, body) -> None:
        delivery_tag = method.delivery_tag

        if log_message_metadata:
            logger.info(
                "Received conversation MQ message: delivery_tag=%s, payload_bytes=%d",
                delivery_tag,
                len(body),
            )

        def worker_task():
            work_id = None

            def close_work() -> None:
                # After the ack or nack, so no copy can appear once the work is closed.
                if work_id is not None:
                    _executor.submit(work_guard.finish, work_id)

            def acknowledge_only() -> None:
                ch.basic_ack(delivery_tag=delivery_tag)
                close_work()

            def reject() -> None:
                ch.basic_nack(delivery_tag=delivery_tag, requeue=False)
                close_work()

            try:
                refs = work_guard.owner_refs(body)
                if refs:
                    work_id = work_guard.begin(refs)
                    if work_id is None:
                        logger.info("Dropping refused command: tag=%s", delivery_tag)
                        ch.connection.add_callback_threadsafe(acknowledge_only)
                        return
                with work_guard.running(work_id):
                    result = wrapped_handler(body)
                if work_id is not None and not work_guard.is_active(work_id):
                    ch.connection.add_callback_threadsafe(acknowledge_only)
                    return

                def safe_publish_and_ack():
                    request_id = result.request_id
                    try:
                        publish_ai_result(ch, result)
                        ch.basic_ack(delivery_tag=delivery_tag)
                        if request_id:
                            with _cache_lock:
                                _result_cache.pop(request_id, None)
                                _publish_attempts.pop(request_id, None)
                    except Exception:
                        logger.exception(
                            "Result publish failed: tag=%s, request_id=%s",
                            delivery_tag,
                            request_id,
                        )
                        with _cache_lock:
                            attempts = (
                                _publish_attempts.get(
                                    request_id or str(delivery_tag), 0
                                )
                                + 1
                            )
                            _publish_attempts[request_id or str(delivery_tag)] = (
                                attempts
                            )
                        ch.basic_nack(
                            delivery_tag=delivery_tag,
                            requeue=attempts < MQ_RESULT_PUBLISH_MAX_ATTEMPTS,
                        )
                    close_work()

                ch.connection.add_callback_threadsafe(safe_publish_and_ack)
            except Exception:
                logger.exception("Handler failed, tag=%s", delivery_tag)
                ch.connection.add_callback_threadsafe(reject)

        _executor.submit(worker_task)

    return wrapper


def start_all_consumers(
    channel: pika.adapters.blocking_connection.BlockingChannel,
) -> None:
    """Start consuming from all AI workflow queues with prefetch=1 for fair distribution.
    启动所有消费者：prefetch_count=1 保证消息在多个 worker 间公平分发，防止单个任务阻塞后续消息。"""
    channel.confirm_delivery()
    channel.basic_qos(prefetch_count=MQ_WORKER_THREADS)

    channel.basic_consume(
        queue=JOB_PARSE_REQUEST_QUEUE,
        on_message_callback=_async_handler(handle_job_message),
        auto_ack=False,
    )
    channel.basic_consume(
        queue=RESUME_PARSE_REQUEST_QUEUE,
        on_message_callback=_async_handler(handle_resume_message),
        auto_ack=False,
    )
    channel.basic_consume(
        queue=CONVERSATION_REQUEST_QUEUE,
        on_message_callback=_async_handler(
            handle_conversation_message, log_message_metadata=True
        ),
        auto_ack=False,
    )
    channel.basic_consume(
        queue=JOB_RANK_REQUEST_QUEUE,
        on_message_callback=_async_handler(handle_job_rank_message),
        auto_ack=False,
    )
    channel.basic_consume(
        queue=CONVERSATION_COMPACT_REQUEST_QUEUE,
        on_message_callback=_async_handler(handle_compact_message),
        auto_ack=False,
    )
    channel.start_consuming()
