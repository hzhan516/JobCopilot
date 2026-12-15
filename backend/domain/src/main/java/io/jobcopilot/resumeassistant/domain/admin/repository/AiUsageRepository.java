package io.jobcopilot.resumeassistant.domain.admin.repository;

/** Read-only usage figures about requests sent to the AI service. */
public interface AiUsageRepository {

    /**
     * Counts the AI requests that still have records: every chat message a user sent (each one asks for a reply),
     * every job submitted for parsing and every resume version submitted for parsing.
     */
    long countAiRequests();
}
