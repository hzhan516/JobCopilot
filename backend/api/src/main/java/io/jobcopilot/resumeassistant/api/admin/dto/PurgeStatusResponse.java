package io.jobcopilot.resumeassistant.api.admin.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/** A purge as an administrator sees it: identifiers, state and counts, never content. */
public record PurgeStatusResponse(UUID userId, String origin, String state, LocalDateTime requestedAt,
                                  LocalDateTime completedAt, String pendingReason, int openWork,
                                  int unresolvedWork) {
}
