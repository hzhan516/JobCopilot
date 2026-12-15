"""The backend decides whether an account may still be worked on; consumers obey."""

import json
from unittest.mock import MagicMock

import pytest

from app.mq import consumer, work_guard
from app.worker.consumers import feedback


class FakeBackend:
    def __init__(self, granted: bool = True, outages: int = 0) -> None:
        self.granted = granted
        self.active = True
        self.outages = outages
        self.calls: list[tuple[str, str]] = []

    def send(self, method: str, path: str, payload: dict | None = None) -> dict:
        self.calls.append((method, path))
        if self.outages:
            self.outages -= 1
            raise work_guard.BackendUnavailable("synthetic outage")
        if method == "POST":
            return {
                "granted": self.granted,
                "workId": "w-1" if self.granted else None,
            }
        return {"active": self.active}


@pytest.fixture
def backend(monkeypatch: pytest.MonkeyPatch) -> FakeBackend:
    fake = FakeBackend()
    monkeypatch.setattr(work_guard, "_send", fake.send)
    monkeypatch.setattr(work_guard, "_pause", lambda seconds: None)
    return fake


def deliver(handler: MagicMock, publish: MagicMock, monkeypatch) -> MagicMock:
    monkeypatch.setattr(consumer._executor, "submit", lambda fn, *a: fn(*a))
    monkeypatch.setattr(consumer, "publish_ai_result", publish)
    channel = MagicMock()
    channel.connection.add_callback_threadsafe.side_effect = lambda fn: fn()
    body = json.dumps({"userId": "u-1", "conversationId": "c-1"}).encode()
    consumer._async_handler(handler)(channel, MagicMock(delivery_tag=3), None, body)
    return channel


def test_refused_work_is_dropped_without_running(backend, monkeypatch):
    backend.granted = False
    handler, publish = MagicMock(), MagicMock()

    channel = deliver(handler, publish, monkeypatch)

    handler.assert_not_called()
    publish.assert_not_called()
    channel.basic_ack.assert_called_once_with(delivery_tag=3)


def test_granted_work_is_closed_after_its_result(backend, monkeypatch):
    handler = MagicMock(return_value=MagicMock(request_id=None))
    publish = MagicMock(
        side_effect=lambda *a: backend.calls.append(("publish", "result"))
    )

    deliver(handler, publish, monkeypatch)

    assert [method for method, _ in backend.calls] == [
        "POST",
        "GET",
        "publish",
        "DELETE",
    ]
    assert backend.calls[-1] == ("DELETE", "/w-1")


def test_an_unreachable_backend_pauses_the_work(backend, monkeypatch):
    backend.outages = 3
    handler = MagicMock(return_value=MagicMock(request_id=None))

    deliver(handler, MagicMock(), monkeypatch)

    assert [method for method, _ in backend.calls][:4] == ["POST"] * 4
    handler.assert_called_once()


def test_revoked_work_makes_no_model_call_and_publishes_nothing(backend, monkeypatch):
    def revoked(body: bytes):
        backend.active = False
        with pytest.raises(work_guard.WorkRefused):
            work_guard.ensure_still_permitted()
        return MagicMock(request_id=None)

    publish = MagicMock()

    deliver(MagicMock(side_effect=revoked), publish, monkeypatch)

    publish.assert_not_called()


def test_no_check_outside_message_processing(backend):
    work_guard.ensure_still_permitted()

    assert backend.calls == []


def test_refused_feedback_is_not_buffered(backend, mock_redis_buffer):
    backend.granted = False
    channel = MagicMock()
    body = json.dumps(
        {
            "matchId": "m",
            "userId": "u-1",
            "resumeVersionId": "r",
            "jobId": "j",
            "feedbackType": "APPLY",
        }
    ).encode()

    feedback.handle_feedback_message(channel, MagicMock(delivery_tag=5), None, body)

    mock_redis_buffer.append.assert_not_called()
    channel.basic_ack.assert_called_once_with(delivery_tag=5)
