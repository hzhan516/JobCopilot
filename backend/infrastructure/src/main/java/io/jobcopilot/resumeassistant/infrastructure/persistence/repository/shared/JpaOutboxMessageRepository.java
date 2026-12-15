package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.shared;

import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.shared.OutboxMessageJpaEntity;
import io.jobcopilot.resumeassistant.types.enums.OutboxStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Outbox 消息 JPA 仓储
 * Outbox message JPA repository
 */
@Repository
public interface JpaOutboxMessageRepository extends JpaRepository<OutboxMessageJpaEntity, String> {

    List<OutboxMessageJpaEntity> findByStatus(OutboxStatus status);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update OutboxMessageJpaEntity o
            set o.status = io.jobcopilot.resumeassistant.types.enums.OutboxStatus.PROCESSING,
                o.claimId = :claimId, o.workerId = :workerId, o.lockedAt = :now,
                o.attemptCount = o.attemptCount + 1
            where o.id = :id
              and o.status in (io.jobcopilot.resumeassistant.types.enums.OutboxStatus.PENDING,
                               io.jobcopilot.resumeassistant.types.enums.OutboxStatus.FAILED)
              and (o.nextAttemptAt is null or o.nextAttemptAt <= :now)
            """)
    int tryClaim(String id, String claimId, String workerId, LocalDateTime now);

    @Modifying(clearAutomatically = true)
    @Query("""
            update OutboxMessageJpaEntity o set o.nextAttemptAt = :nextAttemptAt
            where o.id = :id
              and o.status in (io.jobcopilot.resumeassistant.types.enums.OutboxStatus.PENDING,
                               io.jobcopilot.resumeassistant.types.enums.OutboxStatus.FAILED)
            """)
    int postpone(String id, LocalDateTime nextAttemptAt);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update OutboxMessageJpaEntity o
            set o.status = :status, o.sentAt = :sentAt, o.nextAttemptAt = :nextAttemptAt,
                o.lastErrorCode = :lastErrorCode, o.payload = :payload,
                o.claimId = null, o.workerId = null, o.lockedAt = null
            where o.id = :id and o.claimId = :claimId
            """)
    int finishClaim(String id, String claimId, OutboxStatus status, LocalDateTime sentAt,
                    LocalDateTime nextAttemptAt, String lastErrorCode, String payload);

    void deleteByStatusAndSentAtBefore(OutboxStatus status, LocalDateTime cutoff);

    @Query("""
            select o from OutboxMessageJpaEntity o
            where o.status in (io.jobcopilot.resumeassistant.types.enums.OutboxStatus.PENDING,
                               io.jobcopilot.resumeassistant.types.enums.OutboxStatus.FAILED)
              and (o.nextAttemptAt is null or o.nextAttemptAt <= :now)
            order by o.createdAt asc
            """)
    List<OutboxMessageJpaEntity> findDueForDelivery(LocalDateTime now, Pageable pageable);

    @Query("""
            select o from OutboxMessageJpaEntity o
            where o.status = io.jobcopilot.resumeassistant.types.enums.OutboxStatus.PROCESSING
              and o.lockedAt < :cutoff
            order by o.lockedAt asc
            """)
    List<OutboxMessageJpaEntity> findStaleProcessing(LocalDateTime cutoff, Pageable pageable);
}
