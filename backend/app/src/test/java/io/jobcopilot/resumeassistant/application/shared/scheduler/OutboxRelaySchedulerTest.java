package io.jobcopilot.resumeassistant.application.shared.scheduler;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.domain.shared.entity.OutboxMessage;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import io.jobcopilot.resumeassistant.domain.shared.repository.OutboxMessageRepository;
import io.jobcopilot.resumeassistant.types.enums.OutboxStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxRelaySchedulerTest {

    @Mock
    private OutboxMessageRepository repository;
    @Mock
    private OutboxRelayTransactionService transactions;
    @Mock
    private OutboxRabbitPublisher publisher;

    private OutboxRelayScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new OutboxRelayScheduler(repository, transactions, publisher);
        ReflectionTestUtils.setField(scheduler, "batchSize", 100);
        ReflectionTestUtils.setField(scheduler, "maxAttempts", 5);
        ReflectionTestUtils.setField(scheduler, "staleProcessingSeconds", 120L);
        ReflectionTestUtils.setField(scheduler, "confirmTimeoutSeconds", 10L);
        lenient().when(repository.findStaleProcessing(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of());
    }

    @Test
    void confirmedPublishMarksClaimedMessageSent() throws Exception {
        OutboxMessage candidate = OutboxMessage.createPending("ex", "rk", "{}");
        OutboxMessage claimed = claimed(candidate);
        when(repository.findDueForDelivery(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(candidate));
        when(transactions.claim(eq(candidate.getId()), anyString(), any(LocalDateTime.class)))
                .thenReturn(claimed);

        scheduler.relayPendingMessages();

        verify(publisher).publish(claimed, 10L);
        verify(transactions).markSent(claimed);
        verify(transactions, never()).markFailed(any(), anyBoolean(), anyString(), any(), anyInt());
    }

    @Test
    void failedPublishSchedulesBoundedRetry() throws Exception {
        OutboxMessage candidate = OutboxMessage.createPending("ex", "rk", "{}");
        OutboxMessage claimed = claimed(candidate);
        when(repository.findDueForDelivery(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(candidate));
        when(transactions.claim(eq(candidate.getId()), anyString(), any(LocalDateTime.class)))
                .thenReturn(claimed);
        doThrow(new IllegalStateException("broker unavailable"))
                .when(publisher).publish(claimed, 10L);

        scheduler.relayPendingMessages();

        // An unexplained failure does not prove the broker holds no copy.
        verify(transactions).markFailed(eq(claimed), eq(false), eq("BROKER_UNAVAILABLE"),
                any(LocalDateTime.class), eq(5));
        verify(transactions, never()).markSent(any());
    }

    @Test
    void refusedPublishIsAKnownOutcome() throws Exception {
        OutboxMessage candidate = OutboxMessage.createPending("ex", "rk", "{}");
        OutboxMessage claimed = claimed(candidate);
        when(repository.findDueForDelivery(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(candidate));
        when(transactions.claim(eq(candidate.getId()), anyString(), any(LocalDateTime.class)))
                .thenReturn(claimed);
        doThrow(new PublishRejectedException("synthetic nack")).when(publisher).publish(claimed, 10L);

        scheduler.relayPendingMessages();

        verify(transactions).markFailed(eq(claimed), eq(true), anyString(), any(LocalDateTime.class), eq(5));
    }

    @Test
    void confirmLostWithItsChannelIsNotAKnownOutcome() {
        // Spring reports pending confirms as NACKs, with a cause, when the channel closes under them.
        assertThatThrownBy(() -> publishAnswering(new CorrelationData.Confirm(false, "Channel closed by application")))
                .isInstanceOf(IllegalStateException.class)
                .isNotInstanceOf(PublishRejectedException.class);
        assertThatThrownBy(() -> publishAnswering(new CorrelationData.Confirm(false, null)))
                .isInstanceOf(PublishRejectedException.class);
    }

    private static void publishAnswering(CorrelationData.Confirm confirm) throws Exception {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        doAnswer(call -> call.<CorrelationData>getArgument(3).getFuture().complete(confirm))
                .when(rabbit).convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        new OutboxRabbitPublisher(rabbit, new ObjectMapper())
                .publish(OutboxMessage.createPending("ex", "rk", "{}"), 1L);
    }

    @Test
    void restrictedAccountsCommandIsNotSent() throws Exception {
        OutboxMessage candidate = OutboxMessage.createPending("ex", "rk", "{}");
        when(repository.findDueForDelivery(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(candidate));
        when(transactions.claim(eq(candidate.getId()), anyString(), any(LocalDateTime.class)))
                .thenThrow(new AccountRestrictedException(null));

        scheduler.relayPendingMessages();

        verifyNoInteractions(publisher);
        // Left due, a hundred such commands would fill every batch until the purge finishes.
        verify(transactions).postpone(eq(candidate.getId()), any(LocalDateTime.class));
    }

    @Test
    void staleProcessingClaimsAreRecoveredBeforePolling() {
        OutboxMessage stale = claimed(OutboxMessage.createPending("ex", "rk", "{}"));
        when(repository.findStaleProcessing(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(stale));
        when(repository.findDueForDelivery(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of());

        scheduler.relayPendingMessages();

        verify(transactions).recoverStale(eq(stale.getId()), any(LocalDateTime.class));
    }

    @Test
    void outboxEntityTransitionsToDeadAtMaxAttempt() {
        OutboxMessage message = OutboxMessage.createPending("ex", "rk", "{}");
        LocalDateTime now = LocalDateTime.now();
        for (int attempt = 1; attempt <= 5; attempt++) {
            message.markProcessing("worker", "claim", now);
            message.markFailed("BROKER_UNAVAILABLE", now.plusSeconds(2), 5);
        }
        assertThat(message.getStatus()).isEqualTo(OutboxStatus.DEAD);
        assertThat(message.getAttemptCount()).isEqualTo(5);
        assertThat(message.getNextAttemptAt()).isNull();
    }

    private static OutboxMessage claimed(OutboxMessage message) {
        message.markProcessing("worker", "claim", LocalDateTime.now());
        return message;
    }
}
