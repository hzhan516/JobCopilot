from unittest.mock import MagicMock, patch, AsyncMock
import asyncio
import pytest

from app import worker_main
from app.worker_main import run_worker
from app.config import FEEDBACK_REQUEST_QUEUE


@patch("app.worker_main.create_worker_connection")
@patch("app.worker_main.setup_feedback_queue")
def test_feedback_consumer_sets_up_and_consumes(mock_setup, mock_create_conn):
    """Should create connection, setup queue, configure QoS and start consuming / 应创建连接、设置队列、配置 QoS 并开始消费"""
    connection, channel = worker_main._open_feedback_channel()
    worker_main._consume_feedback(channel)

    assert connection is mock_create_conn.return_value
    mock_setup.assert_called_once_with(channel)
    channel.basic_qos.assert_called_once_with(prefetch_count=1)
    consume_call = channel.basic_consume.call_args
    assert consume_call.kwargs["queue"] == FEEDBACK_REQUEST_QUEUE
    assert consume_call.kwargs["auto_ack"] is False
    assert callable(consume_call.kwargs["on_message_callback"])
    channel.start_consuming.assert_called_once()


@pytest.mark.asyncio
@patch.object(worker_main.consumer, "stop")
@patch.object(worker_main.consumer, "start")
@patch("app.worker_main.AsyncIOScheduler")
@patch("app.worker_main.IncrementalTrainer")
async def test_run_worker_starts_scheduler_and_trains(
    mock_trainer_cls, mock_scheduler_cls, mock_start, mock_stop
):
    """Should start MQ thread, scheduler and run initial training / 应启动 MQ 线程、调度器和首次训练"""
    mock_trainer = MagicMock()
    mock_trainer.try_retrain = AsyncMock()
    mock_trainer_cls.return_value = mock_trainer

    mock_scheduler = MagicMock()
    mock_scheduler_cls.return_value = mock_scheduler

    # Cancel the infinite sleep quickly
    async def cancel_after_short():
        await asyncio.sleep(0.01)
        for task in asyncio.all_tasks():
            if task is not asyncio.current_task():
                task.cancel()

    try:
        await asyncio.wait_for(
            asyncio.gather(
                run_worker(),
                cancel_after_short(),
            ),
            timeout=1,
        )
    except (asyncio.CancelledError, asyncio.TimeoutError):
        pass

    mock_start.assert_called_once()
    mock_stop.assert_called_once()
    mock_scheduler.add_job.assert_called_once()
    job_call = mock_scheduler.add_job.call_args
    assert job_call.args[0] == mock_trainer.try_retrain
    assert job_call.kwargs["hour"] == 2
    assert job_call.kwargs["minute"] == 0
    mock_scheduler.start.assert_called_once()
    mock_trainer.try_retrain.assert_awaited_once()
    # scheduler.shutdown is not called here because the task is cancelled
    # (CancelledError) rather than stopped via KeyboardInterrupt/SystemExit
