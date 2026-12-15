package io.jobcopilot.resumeassistant.domain.user.repository;

import io.jobcopilot.resumeassistant.domain.user.entity.AccountPurge;
import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.types.enums.PurgeState;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Purge tasks. State changes made by a worker apply only while it still holds its claim. */
public interface AccountPurgeRepository {

    /**
     * Restricts the account and records its task in the caller's transaction. It waits for writes of this
     * account that are in flight, so none of them can commit after acceptance.
     *
     * @return false when the account already has a task
     */
    boolean accept(UUID userId, PurgeOrigin origin);

    void attachProgressToken(UUID userId, String tokenHash, LocalDateTime expiresAt);

    Optional<AccountPurge> find(UUID userId);

    Optional<AccountPurge> findByProgressToken(String tokenHash, LocalDateTime now);

    /** Unfinished tasks first, newest first. */
    List<AccountPurge> list(int limit);

    /** Claims the next due task; a claim another worker holds is skipped until it expires. */
    Optional<AccountPurge> claimDue(String claimId, LocalDateTime now, LocalDateTime claimedUntil);

    boolean release(UUID userId, String claimId, PurgeState state, String reason, int attempts,
                    LocalDateTime nextAttemptAt);

    boolean complete(UUID userId, String claimId, LocalDateTime now);

    /** Makes a task due again with a fresh retry budget. */
    void retryNow(UUID userId);

    int deleteCompletedBefore(LocalDateTime cutoff);
}
