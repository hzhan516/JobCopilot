"""Return messages from the shared dead-letter queue to the queue they died in."""

import time

import pika
from pika.exceptions import NackError, UnroutableError

# ponytail: one bounded pass from the head of the queue. More than this many
# other-queue messages ahead hide the rest; use per-queue DLQs if that happens.
MAX_MESSAGES = 1000
MAX_SECONDS = 20.0
# Shared with the backend's account purge. An exclusive queue rather than a lease: the
# broker frees it exactly when its holder's connection, and unacked messages, are gone.
SWEEP_LOCK = "purge.queue-sweep"


def _origin(properties: pika.BasicProperties | None) -> str | None:
    """Queue named by the broker's most recent dead-letter record, if any."""
    headers = (properties.headers if properties else None) or {}
    deaths = headers.get("x-death")
    if isinstance(deaths, list) and deaths and isinstance(deaths[0], dict):
        return deaths[0].get("queue")
    return None


def _without_death_history(properties: pika.BasicProperties) -> pika.BasicProperties:
    """Drop broker bookkeeping so a repeat failure records its own origin."""
    properties.headers = {
        name: value
        for name, value in properties.headers.items()
        if name != "x-death"
        and not name.startswith(("x-first-death-", "x-last-death-"))
    }
    return properties


def retry_dead_letters(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    queue: str,
    dlq: str,
    max_messages: int = MAX_MESSAGES,
    max_seconds: float = MAX_SECONDS,
) -> dict[str, int]:
    """Move messages that died in ``queue`` back to it; keep every other one.

    Delivery is at least once: a crash between the broker's confirm and the ACK
    leaves a copy in both queues, so consumers must tolerate a repeat.

    Refused by the broker (``ChannelClosedByBroker``) while a purge holds the queues.
    """
    channel.queue_declare(queue=SWEEP_LOCK, exclusive=True, auto_delete=True)
    try:
        return _retry_pass(channel, queue, dlq, max_messages, max_seconds)
    finally:
        if channel.is_open:
            channel.queue_delete(queue=SWEEP_LOCK)


def _retry_pass(
    channel: pika.adapters.blocking_connection.BlockingChannel,
    queue: str,
    dlq: str,
    max_messages: int,
    max_seconds: float,
) -> dict[str, int]:
    total = channel.queue_declare(queue=dlq, passive=True).method.message_count
    channel.confirm_delivery()
    deadline = time.monotonic() + max_seconds
    counts = {"scanned": 0, "requeued": 0, "skipped": 0, "failed": 0}
    kept: list[int] = []
    while counts["scanned"] < min(total, max_messages) and time.monotonic() < deadline:
        method, properties, body = channel.basic_get(queue=dlq, auto_ack=False)
        if method is None:
            break
        counts["scanned"] += 1
        # The destination is the queue the administrator chose; message metadata
        # only decides whether a message is eligible.
        if _origin(properties) != queue:
            kept.append(method.delivery_tag)
            counts["skipped"] += 1
            continue
        try:
            channel.basic_publish(
                exchange="",
                routing_key=queue,
                body=body,
                properties=_without_death_history(properties),
                mandatory=True,
            )
        except (NackError, UnroutableError):
            kept.append(method.delivery_tag)
            counts["failed"] += 1
            continue
        channel.basic_ack(delivery_tag=method.delivery_tag)
        counts["requeued"] += 1
    # Released only now so the pass never reads the same message twice.
    for delivery_tag in kept:
        channel.basic_nack(delivery_tag=delivery_tag, requeue=True)
    return {**counts, "remaining": max(total - counts["scanned"], 0)}
