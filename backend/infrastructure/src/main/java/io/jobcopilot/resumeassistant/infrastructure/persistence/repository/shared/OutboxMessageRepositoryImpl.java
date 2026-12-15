package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.shared;

import io.jobcopilot.resumeassistant.domain.shared.entity.OutboxMessage;
import io.jobcopilot.resumeassistant.domain.shared.repository.OutboxMessageRepository;
import io.jobcopilot.resumeassistant.infrastructure.persistence.mapper.shared.OutboxMessagePersistenceMapper;
import io.jobcopilot.resumeassistant.types.enums.OutboxStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;

/**
 * Outbox 消息仓储实现
 * Outbox message repository implementation
 */
@Repository
@RequiredArgsConstructor
public class OutboxMessageRepositoryImpl implements OutboxMessageRepository {

    private final JpaOutboxMessageRepository jpaRepository;
    private final OutboxMessagePersistenceMapper mapper;

    @Override
    public OutboxMessage save(OutboxMessage message) {
        return mapper.toDomain(jpaRepository.save(mapper.toJpaEntity(message)));
    }

    @Override
    public Optional<OutboxMessage> findById(String id) {
        return jpaRepository.findById(id).map(mapper::toDomain);
    }

    @Override
    public boolean tryClaim(String id, String claimId, String workerId, LocalDateTime now) {
        return jpaRepository.tryClaim(id, claimId, workerId, now) == 1;
    }

    @Override
    public boolean finishClaim(OutboxMessage message, String claimId) {
        return jpaRepository.finishClaim(message.getId(), claimId, message.getStatus(), message.getSentAt(),
                message.getNextAttemptAt(), message.getLastErrorCode(), message.getPayload()) == 1;
    }

    @Override
    public void postpone(String id, LocalDateTime nextAttemptAt) {
        jpaRepository.postpone(id, nextAttemptAt);
    }

    @Override
    public List<OutboxMessage> findDueForDelivery(LocalDateTime now, int limit) {
        return jpaRepository.findDueForDelivery(now, PageRequest.of(0, limit)).stream()
                .map(mapper::toDomain)
                .toList();
    }

    @Override
    public List<OutboxMessage> findStaleProcessing(LocalDateTime cutoff, int limit) {
        return jpaRepository.findStaleProcessing(cutoff, PageRequest.of(0, limit)).stream()
                .map(mapper::toDomain)
                .toList();
    }

    @Override
    public List<OutboxMessage> findByStatus(OutboxStatus status) {
        return jpaRepository.findByStatus(status).stream()
                .map(mapper::toDomain)
                .collect(Collectors.toList());
    }

    @Override
    public void deleteByStatusAndSentAtBefore(OutboxStatus status, LocalDateTime cutoff) {
        jpaRepository.deleteByStatusAndSentAtBefore(status, cutoff);
    }
}
