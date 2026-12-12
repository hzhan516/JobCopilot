import asyncio
import logging
import signal
from apscheduler.schedulers.asyncio import AsyncIOScheduler
from app.worker.scheduler.trainer import IncrementalTrainer
from app.worker.consumers.rabbitmq_setup import (
    create_worker_connection,
    setup_feedback_queue,
)
from app.worker.consumers.feedback import handle_feedback_message
from app.config import FEEDBACK_REQUEST_QUEUE, LOG_LEVEL
from app.logging_setup import configure_logging
from app.mq.supervisor import STATE_DIR, ConsumerSupervisor

configure_logging(LOG_LEVEL)
logger = logging.getLogger(__name__)


def _open_feedback_channel() -> tuple:
    connection = create_worker_connection()
    channel = connection.channel()
    setup_feedback_queue(channel)
    return connection, channel


def _consume_feedback(channel) -> None:
    channel.add_on_cancel_callback(lambda _: channel.stop_consuming())
    channel.basic_qos(prefetch_count=1)
    channel.basic_consume(
        queue=FEEDBACK_REQUEST_QUEUE,
        on_message_callback=handle_feedback_message,
        auto_ack=False,
    )
    channel.start_consuming()


consumer = ConsumerSupervisor(
    _open_feedback_channel, _consume_feedback, state_dir=STATE_DIR
)


async def run_worker():
    logger.info("Starting AI Worker...")

    stopping = asyncio.Event()
    # Without a handler SIGTERM would kill the process mid-message.
    asyncio.get_running_loop().add_signal_handler(signal.SIGTERM, stopping.set)
    consumer.start()

    trainer = IncrementalTrainer()

    scheduler = AsyncIOScheduler()
    scheduler.add_job(
        trainer.try_retrain,
        "cron",
        hour=2,
        minute=0,
        id="daily_model_retrain",
        replace_existing=True,
    )
    scheduler.start()
    logger.info("APScheduler started: daily retrain at 02:00 UTC")

    await trainer.try_retrain()

    try:
        await stopping.wait()
    finally:
        scheduler.shutdown(wait=False)
        consumer.stop()


if __name__ == "__main__":
    asyncio.run(run_worker())
