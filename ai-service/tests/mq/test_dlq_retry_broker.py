"""Shared dead-letter retry against a real broker; set TEST_RABBITMQ_URL to run."""

import os
import uuid

import pika
import pytest

from app.mq.dlq_retry import SWEEP_LOCK, retry_dead_letters

URL = os.getenv("TEST_RABBITMQ_URL")
pytestmark = pytest.mark.skipif(not URL, reason="TEST_RABBITMQ_URL is not set")


@pytest.fixture
def broker():
    connection = pika.BlockingConnection(pika.URLParameters(URL))
    channel = connection.channel()
    run = uuid.uuid4().hex
    dlx, dlq = f"t.{run}.dlx", f"t.{run}.dlq"
    channel.exchange_declare(dlx, "direct")
    channel.queue_declare(dlq)
    channel.queue_bind(dlq, dlx, "dead")
    queues = [f"t.{run}.a", f"t.{run}.b"]
    for queue in queues:
        channel.queue_declare(
            queue,
            arguments={
                "x-dead-letter-exchange": dlx,
                "x-dead-letter-routing-key": "dead",
            },
        )
    yield connection, queues, dlq
    cleanup = connection.channel()
    for queue in [*queues, dlq]:
        cleanup.queue_delete(queue)
    cleanup.exchange_delete(dlx)
    connection.close()


def dead_letter(channel, queue, correlation_id):
    channel.basic_publish(
        "",
        queue,
        b'{"requestId": "r"}',
        pika.BasicProperties(correlation_id=correlation_id, delivery_mode=2),
    )
    method, _, _ = next(channel.consume(queue, inactivity_timeout=5))
    channel.basic_reject(method.delivery_tag, requeue=False)
    channel.cancel()


def depth(channel, queue):
    return channel.queue_declare(queue, passive=True).method.message_count


def test_requeues_only_messages_that_died_in_the_chosen_queue(broker):
    connection, (a, b), dlq = broker
    setup = connection.channel()
    dead_letter(setup, a, "from-a-1")
    dead_letter(setup, b, "from-b")
    setup.basic_publish("", dlq, b"no death metadata")
    dead_letter(setup, a, "from-a-2")

    result = retry_dead_letters(connection.channel(), a, dlq)

    assert result == {
        "scanned": 4,
        "requeued": 2,
        "skipped": 2,
        "failed": 0,
        "remaining": 0,
    }
    check = connection.channel()
    assert (depth(check, a), depth(check, b), depth(check, dlq)) == (2, 0, 2)
    _, properties, _ = check.basic_get(a, auto_ack=True)
    assert properties.correlation_id == "from-a-1"
    assert properties.delivery_mode == 2
    assert "x-death" not in (properties.headers or {})


def test_a_message_dies_and_is_retried_again(broker):
    connection, (a, _), dlq = broker
    setup = connection.channel()
    dead_letter(setup, a, "again")
    retry_dead_letters(connection.channel(), a, dlq)
    method, _, _ = setup.basic_get(a)
    setup.basic_reject(method.delivery_tag, requeue=False)

    assert retry_dead_letters(connection.channel(), a, dlq)["requeued"] == 1


def test_stops_at_the_batch_bound_without_rereading(broker):
    connection, (a, _), dlq = broker
    setup = connection.channel()
    for index in range(3):
        dead_letter(setup, a, str(index))

    result = retry_dead_letters(connection.channel(), a, dlq, max_messages=2)

    assert (result["requeued"], result["remaining"]) == (2, 1)


def test_keeps_the_message_when_publishing_is_refused(broker):
    connection, (a, _), dlq = broker
    setup = connection.channel()
    dead_letter(setup, a, "kept")
    setup.queue_delete(a)
    setup.queue_declare(
        a, arguments={"x-max-length": 0, "x-overflow": "reject-publish"}
    )

    result = retry_dead_letters(connection.channel(), a, dlq)

    assert (result["requeued"], result["failed"]) == (0, 1)
    assert depth(connection.channel(), dlq) == 1


def test_an_interruption_after_confirm_redelivers_rather_than_loses(broker):
    connection, (a, _), dlq = broker
    dead_letter(connection.channel(), a, "twice")
    interrupted = connection.channel()

    def crash(*args, **kwargs):
        raise KeyboardInterrupt

    interrupted.basic_ack = crash
    with pytest.raises(KeyboardInterrupt):
        retry_dead_letters(interrupted, a, dlq)
    interrupted.close()

    check = connection.channel()
    assert (depth(check, a), depth(check, dlq)) == (1, 1)


def test_is_refused_while_a_purge_is_going_through_the_queues(broker):
    connection, (a, _), dlq = broker
    dead_letter(connection.channel(), a, "held")
    with pika.BlockingConnection(pika.URLParameters(URL)) as purge:
        purge.channel().queue_declare(SWEEP_LOCK, exclusive=True, auto_delete=True)

        with pytest.raises(pika.exceptions.ChannelClosedByBroker):
            retry_dead_letters(connection.channel(), a, dlq)

        assert depth(connection.channel(), dlq) == 1
    assert retry_dead_letters(connection.channel(), a, dlq)["requeued"] == 1
    # The lock is given back with the pass, not only with the connection.
    with pika.BlockingConnection(pika.URLParameters(URL)) as purge:
        purge.channel().queue_declare(SWEEP_LOCK, exclusive=True, auto_delete=True)
