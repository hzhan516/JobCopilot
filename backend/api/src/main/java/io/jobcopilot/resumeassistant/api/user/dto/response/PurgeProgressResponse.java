package io.jobcopilot.resumeassistant.api.user.dto.response;

import java.time.LocalDateTime;

/** What the holder of a progress secret may see: the state of that one task, without any identity. */
public record PurgeProgressResponse(String state, LocalDateTime requestedAt, LocalDateTime completedAt) {
}
