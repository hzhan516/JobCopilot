import threading

from app.mq.supervisor import ConsumerSupervisor, check_heartbeat


class FakeConnection:
    def __init__(self):
        self.closed = False
        self.scheduled = []
        self.is_open = True

    def call_later(self, delay, callback):
        self.scheduled.append(callback)

    def add_callback_threadsafe(self, callback):
        callback()

    def close(self):
        self.closed, self.is_open = True, False


class Script:
    """Plays one outcome per connection attempt and stops the supervisor at the end."""

    def __init__(self, *outcomes):
        self.outcomes = list(outcomes)
        self.connections = []
        self.seen_connected = []
        self.delays = []
        self.supervisor = ConsumerSupervisor(
            self.open, self.consume, jitter=lambda: 1.0
        )
        self.supervisor._stop.wait = self.delays.append

    def open(self):
        outcome = self.outcomes[0]
        if outcome == "refused":
            self.advance()
            raise ConnectionError("broker down")
        connection = FakeConnection()
        self.connections.append(connection)
        return connection, object()

    def consume(self, channel):
        self.connections[-1].scheduled.pop(0)()
        self.seen_connected.append(self.supervisor.connected)
        if self.advance() == "lost":
            raise ConnectionError("connection lost")

    def advance(self):
        outcome = self.outcomes.pop(0)
        if not self.outcomes:
            self.supervisor._stop.set()
        return outcome


def test_keeps_retrying_long_after_the_old_limit_with_bounded_backoff():
    script = Script(*["refused"] * 30, "returned")

    script.supervisor.run()

    assert script.seen_connected == [True]
    assert script.delays[:6] == [1, 2, 4, 8, 16, 30]
    assert max(script.delays) == 30


def test_reconnects_after_a_lost_connection_and_an_unexpected_return():
    script = Script("returned", "lost", "refused", "returned")

    script.supervisor.run()

    assert script.seen_connected == [True, True, True]
    assert all(connection.closed for connection in script.connections)
    assert script.supervisor.connected is False
    # A successful registration starts the backoff over.
    assert script.delays == [1, 1, 2]


def test_records_why_it_is_not_consuming():
    script = Script("refused", "returned")
    errors = []
    script.supervisor._stop.wait = lambda _: errors.append(script.supervisor.last_error)

    script.supervisor.run()

    assert errors[0] == "ConnectionError"


def test_stop_ends_a_blocked_consumer_promptly():
    release = threading.Event()
    connection = FakeConnection()

    class Channel:
        def stop_consuming(self):
            release.set()

    supervisor = ConsumerSupervisor(
        lambda: (connection, Channel()), lambda channel: release.wait(30)
    )
    supervisor.start()

    supervisor.stop(timeout=5)

    assert not supervisor.alive()
    assert connection.closed


def test_heartbeat_files_separate_a_live_loop_from_a_consuming_one(tmp_path):
    connection = FakeConnection()
    consuming = []

    def consume(channel):
        assert check_heartbeat(tmp_path, "live")
        assert not check_heartbeat(tmp_path, "ready")
        connection.scheduled.pop(0)()
        consuming.append(check_heartbeat(tmp_path, "ready"))
        supervisor._stop.set()

    supervisor = ConsumerSupervisor(
        lambda: (connection, object()), consume, state_dir=tmp_path
    )
    supervisor.run()

    assert consuming == [True]
    assert not check_heartbeat(tmp_path, "ready")
    assert not check_heartbeat(tmp_path, "live", max_age=-1)
