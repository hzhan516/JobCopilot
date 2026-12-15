package io.jobcopilot.resumeassistant.application.shared.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.domain.shared.entity.OutboxMessage;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import org.springframework.amqp.AmqpConnectException;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.jobcopilot.resumeassistant.domain.shared.repository.OutboxMessageRepository;
import io.jobcopilot.resumeassistant.types.enums.OutboxStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Short database transactions for claim and terminal outbox state changes. */
@Component
@RequiredArgsConstructor
class OutboxRelayTransactionService {

    private final OutboxMessageRepository outboxMessageRepository;
    private final AccountWorkRepository works;

    /**
     * Claims a due message and records the send before any I/O, so a purge accepted afterwards still knows a
     * copy may leave the process.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public OutboxMessage claim(String messageId, String workerId, LocalDateTime now) {
        String claimId = UUID.randomUUID().toString();
        if (!outboxMessageRepository.tryClaim(messageId, claimId, workerId, now)) {
            return null;
        }
        OutboxMessage message = outboxMessageRepository.findById(messageId)
                .orElseThrow(() -> new IllegalStateException("Outbox message disappeared: " + messageId));
        Optional<UUID> owner = works.ownerOfMessage(messageId);
        if (owner.isEmpty()) {
            message.abandonUnattributed();
            outboxMessageRepository.finishClaim(message, claimId);
            return null;
        }
        works.openSend(claimId, owner.get());
        return message;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public void markSent(OutboxMessage claimed) {
        String claimId = claimed.getClaimId();
        works.close(claimId);
        claimed.markSent();
        // A recovered or purged message is no longer this claim's to finish.
        outboxMessageRepository.finishClaim(claimed, claimId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public void markFailed(OutboxMessage claimed, boolean outcomeKnown, String errorCode,
                           LocalDateTime nextAttemptAt, int maxAttempts) {
        String claimId = claimed.getClaimId();
        if (outcomeKnown) {
            works.close(claimId);
        } else {
            works.markUncertain(claimId);
        }
        claimed.markFailed(errorCode, nextAttemptAt, maxAttempts);
        outboxMessageRepository.finishClaim(claimed, claimId);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public void postpone(String messageId, LocalDateTime nextAttemptAt) {
        outboxMessageRepository.postpone(messageId, nextAttemptAt);
    }

    /** Frees the message for another sender. The old send stays on record until its sender ends it. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public void recoverStale(String messageId, LocalDateTime now) {
        outboxMessageRepository.findById(messageId).ifPresent(message -> {
            String claimId = message.getClaimId();
            message.recoverStaleClaim(now);
            outboxMessageRepository.finishClaim(message, claimId);
        });
    }
}

/** The broker answered and did not keep the message. */
class PublishRejectedException extends IllegalStateException {

    PublishRejectedException(String message) {
        super(message);
    }
}

/** Performs RabbitMQ I/O outside database transactions and requires publisher confirmation. */
@Component
@RequiredArgsConstructor
class OutboxRabbitPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public void publish(OutboxMessage message, long confirmTimeoutSeconds) throws Exception {
        Object payloadObject = objectMapper.readValue(message.getPayload(), Object.class);
        CorrelationData correlationData = new CorrelationData(message.getId());
        rabbitTemplate.convertAndSend(message.getExchange(), message.getRoutingKey(), payloadObject,
                correlationData);
        CorrelationData.Confirm confirm = correlationData.getFuture()
                .get(confirmTimeoutSeconds, TimeUnit.SECONDS);
        if (!confirm.isAck()) {
            // The broker's own NACK has no cause. One with a cause is Spring giving up on a closed channel, and
            // the broker may well have the message.
            if (confirm.getReason() != null) {
                throw new IllegalStateException("RabbitMQ confirm lost: " + confirm.getReason());
            }
            throw new PublishRejectedException("RabbitMQ NACK");
        }
        if (correlationData.getReturned() != null) {
            throw new PublishRejectedException("RabbitMQ returned unroutable message");
        }
    }
}

/**
 * Claims due outbox rows, publishes them with confirms, and applies bounded backoff retries.
 * ShedLock prevents concurrent schedulers while PROCESSING/lockedAt also makes crash recovery explicit.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelayScheduler {

    private static final long[] BACKOFF_SECONDS = {2, 10, 30, 120, 600};

    private final OutboxMessageRepository outboxMessageRepository;
    private final OutboxRelayTransactionService transactionService;
    private final OutboxRabbitPublisher publisher;

    @Value("${app.outbox.batch-size:100}")
    private int batchSize;

    @Value("${app.outbox.max-attempts:5}")
    private int maxAttempts;

    @Value("${app.outbox.stale-processing-seconds:120}")
    private long staleProcessingSeconds;

    @Value("${app.outbox.publisher-confirm-timeout-seconds:10}")
    private long confirmTimeoutSeconds;

    @Scheduled(fixedDelayString = "${app.outbox.relay-interval-ms:2000}")
    // A name of its own: a replica of the previous release cannot claim since V34, yet would starve this one of a
    // shared lock for minutes during a rolling upgrade.
    @SchedulerLock(name = "OutboxRelayFenced", lockAtMostFor = "5m", lockAtLeastFor = "1s")
    public void relayPendingMessages() {
        LocalDateTime now = LocalDateTime.now();
        recoverStaleClaims(now);

        List<OutboxMessage> dueMessages = outboxMessageRepository.findDueForDelivery(now, batchSize);
        if (dueMessages.isEmpty()) {
            return;
        }

        String workerId = UUID.randomUUID().toString();
        int sent = 0;
        int failed = 0;
        for (OutboxMessage candidate : dueMessages) {
            OutboxMessage claimed = claimUnlessRestricted(candidate.getId(), workerId);
            if (claimed == null) {
                continue;
            }
            try {
                publisher.publish(claimed, confirmTimeoutSeconds);
                transactionService.markSent(claimed);
                sent++;
            } catch (Exception e) {
                failed++;
                String errorCode = classifyError(e);
                LocalDateTime nextAttempt = LocalDateTime.now().plusSeconds(backoffSeconds(claimed.getAttemptCount()));
                log.error("Outbox publish failed: id={}, attempt={}, errorCode={}",
                        claimed.getId(), claimed.getAttemptCount(), errorCode, e);
                transactionService.markFailed(claimed, leftNoCopy(e), errorCode, nextAttempt, maxAttempts);
            }
        }
        log.info("Outbox relay completed: sent={}, failed={}", sent, failed);
    }

    /** A purge accepted since the message was queued refuses the send permit, which rolls the claim back. */
    private OutboxMessage claimUnlessRestricted(String messageId, String workerId) {
        try {
            return transactionService.claim(messageId, workerId, LocalDateTime.now());
        } catch (AccountRestrictedException refused) {
            log.info("Not sending a command of an account that is being purged: id={}", messageId);
            // Left due, these would fill every batch and starve everybody else until the purge finishes.
            transactionService.postpone(messageId,
                    LocalDateTime.now().plusSeconds(BACKOFF_SECONDS[BACKOFF_SECONDS.length - 1]));
            return null;
        }
    }

    /** True only when the failure proves the broker holds no copy of this send. */
    private static boolean leftNoCopy(Exception failure) {
        return failure instanceof PublishRejectedException || failure instanceof AmqpConnectException
                || failure instanceof JsonProcessingException;
    }

    private void recoverStaleClaims(LocalDateTime now) {
        LocalDateTime cutoff = now.minusSeconds(staleProcessingSeconds);
        for (OutboxMessage stale : outboxMessageRepository.findStaleProcessing(cutoff, batchSize)) {
            transactionService.recoverStale(stale.getId(), now);
            log.warn("Recovered stale outbox claim: id={}, workerId={}", stale.getId(), stale.getWorkerId());
        }
    }

    private static long backoffSeconds(int attemptCount) {
        int index = Math.max(0, Math.min(attemptCount - 1, BACKOFF_SECONDS.length - 1));
        return BACKOFF_SECONDS[index];
    }

    private static String classifyError(Exception exception) {
        String name = exception.getClass().getSimpleName().toUpperCase();
        if (name.contains("TIMEOUT")) {
            return "PUBLISH_TIMEOUT";
        }
        if (name.contains("JSON") || name.contains("MAPPING")) {
            return "INVALID_PAYLOAD";
        }
        return "BROKER_UNAVAILABLE";
    }
}
