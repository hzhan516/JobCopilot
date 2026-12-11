package io.jobcopilot.resumeassistant.infrastructure.persistence.entity.admin;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "operational_error_events",
        uniqueConstraints = @UniqueConstraint(columnNames = {"source", "attempt_id"}))
@Getter
@NoArgsConstructor
public class OperationalErrorJpaEntity {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OperationalError.Source source;

    @Column(name = "error_code", nullable = false, length = 64)
    private String errorCode;

    @Column(name = "correlation_id", nullable = false, length = 64)
    private String correlationId;

    @Column(name = "attempt_id", nullable = false, length = 64)
    private String attemptId;

    @Column(nullable = false, length = 200)
    private String summary;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    public OperationalError toDomain() {
        return new OperationalError(id, source, errorCode, correlationId, attemptId, summary, occurredAt);
    }
}
