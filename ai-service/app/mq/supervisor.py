"""Keep one RabbitMQ consumer registered for as long as the process lives.

``python -m app.mq.supervisor live|ready`` is the exec probe for processes
without an HTTP server.
"""

import logging
import random
import sys
import tempfile
import threading
import time
from collections.abc import Callable
from pathlib import Path
from typing import Any

from pika.exceptions import (
    AuthenticationError,
    ChannelClosedByBroker,
    ProbableAccessDeniedError,
    ProbableAuthenticationError,
)

logger = logging.getLogger(__name__)

MIN_DELAY_SECONDS = 1.0
MAX_DELAY_SECONDS = 30.0
HEARTBEAT_SECONDS = 10
HEARTBEAT_MAX_AGE_SECONDS = 60
STATE_DIR = Path(tempfile.gettempdir()) / "jobcopilot-consumer"

# Retrying cannot fix these by itself; they are logged as errors for an operator.
_CONFIGURATION_ERRORS = (
    AuthenticationError,
    ProbableAccessDeniedError,
    ProbableAuthenticationError,
    ChannelClosedByBroker,
)


def check_heartbeat(
    state_dir: Path, name: str, max_age: float = HEARTBEAT_MAX_AGE_SECONDS
) -> bool:
    try:
        return time.time() - (state_dir / name).stat().st_mtime <= max_age
    except FileNotFoundError:
        return False


class ConsumerSupervisor:
    """Connect, consume, and start over whenever consuming ends for any reason.

    ``open_channel`` returns a connection and a channel with the topology declared;
    ``consume`` registers the consumers and blocks.
    """

    def __init__(
        self,
        open_channel: Callable[[], tuple[Any, Any]],
        consume: Callable[[Any], None],
        state_dir: Path | None = None,
        jitter: Callable[[], float] = lambda: random.uniform(0.5, 1.0),
    ) -> None:
        self._open_channel = open_channel
        self._consume = consume
        self._state_dir = state_dir
        self._jitter = jitter
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._connection: Any = None
        self._channel: Any = None
        self._failures = 0
        self.connected = False
        self.last_error: str | None = None

    @property
    def started(self) -> bool:
        return self._thread is not None

    def alive(self) -> bool:
        return self._thread is not None and self._thread.is_alive()

    def start(self) -> None:
        if self.alive():
            return
        self._stop.clear()
        self._thread = threading.Thread(
            target=self.run, name="rabbitmq-consumer-thread", daemon=True
        )
        self._thread.start()

    def stop(self, timeout: float = 10.0) -> None:
        self._stop.set()
        connection, channel = self._connection, self._channel
        if connection is not None and connection.is_open:
            try:
                connection.add_callback_threadsafe(channel.stop_consuming)
            except Exception:
                logger.warning("Consumer connection closed during stop", exc_info=True)
        if self._thread is not None:
            self._thread.join(timeout)

    def run(self) -> None:
        while not self._stop.is_set():
            self._beat_file("live")
            try:
                self._consume_once()
                if not self._stop.is_set():
                    self.last_error = "ConsumerStopped"
                    logger.warning("RabbitMQ consumer returned unexpectedly")
            except _CONFIGURATION_ERRORS as error:
                self.last_error = type(error).__name__
                logger.error(
                    "RabbitMQ refused the consumer; check its settings: %r", error
                )
            except Exception as error:
                self.last_error = type(error).__name__
                logger.warning("RabbitMQ consumer failed: %r", error)
            finally:
                self._release()
            if not self._stop.is_set():
                self._back_off()

    def _consume_once(self) -> None:
        self._connection, self._channel = self._open_channel()
        # Runs inside the consume loop, that is, only once registration succeeded.
        self._connection.call_later(0, self._registered)
        self._consume(self._channel)

    def _registered(self) -> None:
        self.connected = True
        self.last_error = None
        self._failures = 0
        logger.info("RabbitMQ consumers are ready.")
        self._beat()

    def _beat(self) -> None:
        self._beat_file("live")
        self._beat_file("ready")
        self._connection.call_later(HEARTBEAT_SECONDS, self._beat)

    def _beat_file(self, name: str) -> None:
        if self._state_dir is not None:
            self._state_dir.mkdir(parents=True, exist_ok=True)
            (self._state_dir / name).touch()

    def _release(self) -> None:
        self.connected = False
        if self._state_dir is not None:
            (self._state_dir / "ready").unlink(missing_ok=True)
        connection, self._connection, self._channel = self._connection, None, None
        if connection is not None and connection.is_open:
            try:
                connection.close()
            except Exception:
                logger.warning("Could not close the consumer connection", exc_info=True)

    def _back_off(self) -> None:
        delay = min(MAX_DELAY_SECONDS, MIN_DELAY_SECONDS * 2 ** min(self._failures, 10))
        self._failures += 1
        self._beat_file("live")
        self._stop.wait(delay * self._jitter())


if __name__ == "__main__":
    sys.exit(0 if check_heartbeat(STATE_DIR, sys.argv[1]) else 1)
