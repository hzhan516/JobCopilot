package io.jobcopilot.resumeassistant.types.enums;

/** Lifecycle of an accepted account purge. Only {@link #PURGED} means every controlled copy is gone. */
public enum PurgeState {
    ACCEPTED,
    CLEANING,
    RETRY_WAIT,
    NEEDS_VERIFICATION,
    PURGED
}
