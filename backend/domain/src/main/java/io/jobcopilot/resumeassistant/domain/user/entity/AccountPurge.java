package io.jobcopilot.resumeassistant.domain.user.entity;

import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.types.enums.PurgeState;

import java.time.LocalDateTime;
import java.util.UUID;

/** The durable task of one accepted purge; it outlives the user row it removes. */
public record AccountPurge(UUID userId, PurgeOrigin origin, PurgeState state, LocalDateTime requestedAt,
                           LocalDateTime completedAt, String pendingReason, int attempts) {
}
