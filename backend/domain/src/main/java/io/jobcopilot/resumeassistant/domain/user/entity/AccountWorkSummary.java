package io.jobcopilot.resumeassistant.domain.user.entity;

/**
 * Work that may still send or write data of a user.
 *
 * @param open        number of sends, consumer executions and unfinished uploads
 * @param unresolved  those that are past waiting for: unknown outcome, or older than the waiting limit
 */
public record AccountWorkSummary(int open, int unresolved) {
}
