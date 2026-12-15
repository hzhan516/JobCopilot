package io.jobcopilot.resumeassistant.domain.user.repository;

import io.jobcopilot.resumeassistant.domain.user.entity.AccountWorkSummary;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/** The ledger of sends and consumer executions that may still copy or write a user's data. */
public interface AccountWorkRepository {

    /**
     * Records work before it starts, in the caller's transaction.
     *
     * @throws io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException when a purge of
     *         the user has been accepted
     */
    void openSend(String id, UUID userId);

    void openExecution(String id, UUID userId);

    void close(String id);

    /** The sender finished, but whether the broker holds the message is unknown. */
    void markUncertain(String id);

    /** @return true while the work exists and its account is not being purged */
    boolean isStillPermitted(String id);

    AccountWorkSummary summarize(UUID userId, LocalDateTime unresolvedBefore);

    /** Removes unresolved entries an operator has evidence for. @return how many */
    int resolve(UUID userId, LocalDateTime unresolvedBefore);

    /**
     * Owner of the entities a command names, taken from current data.
     *
     * @return empty when an entity does not exist, is owned by somebody else or nothing names an owner
     */
    Optional<UUID> resolveOwner(String userId, String resumeVersionId, String jobId, String conversationId);

    /** The user a queued command belongs to, from its recorded or derivable owner. */
    Optional<UUID> ownerOfMessage(String messageId);
}
