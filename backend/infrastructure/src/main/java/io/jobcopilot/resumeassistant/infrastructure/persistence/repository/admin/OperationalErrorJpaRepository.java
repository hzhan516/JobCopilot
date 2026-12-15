package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.admin;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.admin.OperationalErrorJpaEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class OperationalErrorJpaRepository implements OperationalErrorRepository {

    private final OperationalErrorSpringJpaRepository springRepo;

    @Override
    @Transactional
    public void recordOnce(OperationalError error) {
        springRepo.insertIgnoringDuplicate(error.id(), error.source().name(), error.errorCode(),
                error.correlationId(), error.attemptId(), error.summary(), error.occurredAt());
    }

    @Override
    @Transactional(readOnly = true)
    public List<OperationalError> findSince(LocalDateTime cutoff, int limit) {
        return springRepo.findByOccurredAtAfterOrderByOccurredAtDesc(cutoff, PageRequest.of(0, limit))
                .stream().map(OperationalErrorJpaEntity::toDomain).toList();
    }

    @Override
    @Transactional
    public void deleteBefore(LocalDateTime cutoff) {
        springRepo.deleteOlderThan(cutoff);
    }
}
