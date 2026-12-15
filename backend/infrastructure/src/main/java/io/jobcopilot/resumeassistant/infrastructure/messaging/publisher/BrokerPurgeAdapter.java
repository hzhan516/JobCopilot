package io.jobcopilot.resumeassistant.infrastructure.messaging.publisher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import io.jobcopilot.resumeassistant.domain.shared.port.BrokerPurgePort;
import io.jobcopilot.resumeassistant.domain.user.exception.QueueSweepBusyException;
import io.jobcopilot.resumeassistant.infrastructure.messaging.config.RabbitMqConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Removes a user's copies from the AI queues one message at a time; everybody else's are requeued and no
 * queue is ever purged. Deliveries a consumer currently holds are not visible here: its open work entry
 * keeps the purge waiting until it has finished.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BrokerPurgeAdapter implements BrokerPurgePort {

    // ponytail: one pass over each queue; a longer backlog delays the purge until it has drained.
    private static final int MAX_MESSAGES_PER_QUEUE = 10_000;
    private static final List<String> QUEUES = List.of(
            RabbitMqConfig.QUEUE_REQ_JOB_PARSE, RabbitMqConfig.QUEUE_RES_JOB_PARSE,
            RabbitMqConfig.QUEUE_REQ_RESUME_PARSE, RabbitMqConfig.QUEUE_RES_RESUME_PARSE,
            RabbitMqConfig.QUEUE_REQ_CONVERSATION, RabbitMqConfig.QUEUE_RES_CONVERSATION,
            RabbitMqConfig.QUEUE_REQ_JOB_RANK, RabbitMqConfig.QUEUE_RES_JOB_RANK,
            RabbitMqConfig.QUEUE_REQ_MODEL_INCREMENTAL,
            RabbitMqConfig.QUEUE_REQ_CONVERSATION_COMPACT, RabbitMqConfig.QUEUE_RES_CONVERSATION_COMPACT,
            RabbitMqConfig.QUEUE_DLQ);
    private static final List<String> OWNER_FIELDS = List.of(
            "userId", "resumeId", "jobId", "conversationId", "matchId", "referenceId");

    // Shared with the AI service's dead-letter retry. An exclusive queue rather than a lease: the broker frees
    // it exactly when its holder's connection, and with it the unacknowledged messages, are gone.
    private static final String SWEEP_LOCK = "purge.queue-sweep";

    private final RabbitTemplate rabbitTemplate;
    private final AmqpAdmin amqpAdmin;
    private final ObjectMapper objectMapper;

    @Override
    public int removeMessagesNaming(Set<String> identifiers) {
        AtomicReference<IOException> busy = new AtomicReference<>();
        AtomicBoolean locked = new AtomicBoolean();
        Integer removed;
        try {
            removed = rabbitTemplate.execute(channel -> {
                try {
                    channel.queueDeclare(SWEEP_LOCK, false, true, true, null);
                } catch (IOException refused) {
                    // Thrown from outside: the template would rewrap it here.
                    busy.set(refused);
                    return 0;
                }
                locked.set(true);
                int total = 0;
                for (String queue : QUEUES) {
                    total += removeFrom(channel, queue, identifiers);
                }
                return total;
            });
        } finally {
            if (locked.get()) {
                unlock();
            }
        }
        if (busy.get() != null) {
            throw new QueueSweepBusyException(busy.get());
        }
        return removed == null ? 0 : removed;
    }

    // The lock belongs to the connection, so a sweep whose channel broke has to give it back on another one.
    private void unlock() {
        rabbitTemplate.execute(channel -> channel.queueDelete(SWEEP_LOCK));
    }

    private int removeFrom(Channel channel, String queue, Set<String> identifiers) throws IOException {
        QueueInformation info = amqpAdmin.getQueueInfo(queue);
        if (info == null) {
            return 0;
        }
        if (info.getMessageCount() > MAX_MESSAGES_PER_QUEUE) {
            throw new IllegalStateException("Queue backlog too long to inspect: " + queue);
        }
        return sweep(channel, queue, identifiers);
    }

    private int sweep(Channel channel, String queue, Set<String> identifiers) throws IOException {
        List<Long> kept = new ArrayList<>();
        int removed = 0;
        // Read to the end rather than to a count taken beforehand: a delivery requeued meanwhile would otherwise
        // push the last message past it. The cap only stops a queue that is refilled faster than it is read.
        for (int index = 0; index < MAX_MESSAGES_PER_QUEUE; index++) {
            GetResponse message = channel.basicGet(queue, false);
            if (message == null) {
                break;
            }
            long tag = message.getEnvelope().getDeliveryTag();
            if (names(message.getBody(), identifiers)) {
                channel.basicAck(tag, false);
                removed++;
            } else {
                kept.add(tag);
            }
        }
        // Released only after the pass so it never reads a message twice.
        for (long tag : kept) {
            channel.basicNack(tag, false, true);
        }
        return removed;
    }

    private boolean names(byte[] body, Set<String> identifiers) {
        try {
            JsonNode message = objectMapper.readTree(body);
            return message != null && Stream.concat(OWNER_FIELDS.stream().map(message::get),
                            OWNER_FIELDS.stream().map(field -> message.path("data").get(field)))
                    .anyMatch(value -> value != null && identifiers.contains(value.asText()));
        } catch (IOException notJson) {
            log.debug("Keeping a message that is not JSON and so cannot be attributed", notJson);
            return false;
        }
    }
}
