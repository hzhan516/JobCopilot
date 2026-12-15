package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.admin;

import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.admin.OperationalErrorJpaEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

interface OperationalErrorSpringJpaRepository extends JpaRepository<OperationalErrorJpaEntity, UUID> {

    // ON CONFLICT keeps a duplicate from aborting the surrounding business transaction.
    @Modifying
    @Query(value = """
            INSERT INTO operational_error_events
                (id, source, error_code, correlation_id, attempt_id, summary, occurred_at)
            VALUES (:id, :source, :errorCode, :correlationId, :attemptId, :summary, :occurredAt)
            ON CONFLICT (source, attempt_id) DO NOTHING
            """, nativeQuery = true)
    void insertIgnoringDuplicate(@Param("id") UUID id, @Param("source") String source,
                                 @Param("errorCode") String errorCode,
                                 @Param("correlationId") String correlationId,
                                 @Param("attemptId") String attemptId, @Param("summary") String summary,
                                 @Param("occurredAt") LocalDateTime occurredAt);

    List<OperationalErrorJpaEntity> findByOccurredAtAfterOrderByOccurredAtDesc(LocalDateTime cutoff, Pageable page);

    @Modifying
    @Query("DELETE FROM OperationalErrorJpaEntity e WHERE e.occurredAt < :cutoff")
    void deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);
}
