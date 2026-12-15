"""Register work with the backend before calling a model or producing a side effect.

The backend refuses accounts that are being purged and will not finish a purge
while a registration is open. Without an answer the work waits: guessing could
send a removed account's data to a model.
"""

import contextvars
import json
import logging
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager

import httpx

from app.config import BACKEND_QUERY_TIMEOUT, BACKEND_SERVICE_URL, INTERNAL_API_KEY

logger = logging.getLogger(__name__)

WORK_PATH = "/api/internal/ai/work"
OWNER_FIELDS = ("userId", "resumeId", "jobId", "conversationId")
MAX_PAUSE_SECONDS = 30.0

Sleep = Callable[[float], None]

_current: contextvars.ContextVar[str | None] = contextvars.ContextVar(
    "ai_work_id", default=None
)


class BackendUnavailable(Exception):
    """The backend gave no usable answer."""


class WorkRefused(Exception):
    """The account of the running work may no longer be worked on."""


def _pause(seconds: float) -> None:
    time.sleep(seconds)


def _send(method: str, path: str, payload: dict | None = None) -> dict:
    headers = {"X-Internal-API-Key": INTERNAL_API_KEY} if INTERNAL_API_KEY else {}
    try:
        response = httpx.request(
            method,
            f"{BACKEND_SERVICE_URL.rstrip('/')}{WORK_PATH}{path}",
            json=payload,
            headers=headers,
            timeout=BACKEND_QUERY_TIMEOUT,
        )
        response.raise_for_status()
        return response.json().get("data") or {}
    except (httpx.HTTPError, ValueError) as error:
        raise BackendUnavailable(type(error).__name__) from error


def _answered(
    method: str, path: str, payload: dict | None = None, sleep: Sleep | None = None
) -> dict:
    delay = 1.0
    while True:
        try:
            return _send(method, path, payload)
        except BackendUnavailable as error:
            logger.warning("AI work is paused, backend unavailable: %s", error)
            (sleep or _pause)(delay)
            delay = min(delay * 2, MAX_PAUSE_SECONDS)


def owner_refs(body: bytes) -> dict[str, str]:
    """Identifiers naming the account a command belongs to; empty if unreadable."""
    try:
        payload = json.loads(body.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return {}
    if not isinstance(payload, dict):
        return {}
    return {
        name: payload[name]
        for name in OWNER_FIELDS
        if isinstance(payload.get(name), str) and payload[name]
    }


def begin(refs: dict[str, str], sleep: Sleep | None = None) -> str | None:
    """Permit id for the account, or None when it may not be worked on."""
    answer = _answered("POST", "", refs, sleep)
    return answer.get("workId") if answer.get("granted") else None


def is_active(work_id: str, sleep: Sleep | None = None) -> bool:
    return bool(_answered("GET", f"/{work_id}", sleep=sleep).get("active"))


def finish(work_id: str, sleep: Sleep | None = None) -> None:
    _answered("DELETE", f"/{work_id}", sleep=sleep)


@contextmanager
def running(work_id: str | None) -> Iterator[None]:
    token = _current.set(work_id)
    try:
        yield
    finally:
        _current.reset(token)


def ensure_still_permitted() -> None:
    """Call before every model request; does nothing outside message processing."""
    work_id = _current.get()
    if work_id is not None and not is_active(work_id):
        raise WorkRefused("The account may no longer be worked on")
