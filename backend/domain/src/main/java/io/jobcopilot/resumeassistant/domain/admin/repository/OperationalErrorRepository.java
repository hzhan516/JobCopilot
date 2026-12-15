package io.jobcopilot.resumeassistant.domain.admin.repository;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;

import java.time.LocalDateTime;
import java.util.List;

/** Bounded history of operational failures. */
public interface OperationalErrorRepository {
    /** Joins the caller's transaction; a repeated (source, attemptId) is ignored. */
    void recordOnce(OperationalError error);

    List<OperationalError> findSince(LocalDateTime cutoff, int limit);

    void deleteBefore(LocalDateTime cutoff);
}
