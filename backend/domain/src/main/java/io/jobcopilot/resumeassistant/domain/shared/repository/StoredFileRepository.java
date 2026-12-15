package io.jobcopilot.resumeassistant.domain.shared.repository;

import java.util.List;
import java.util.UUID;

/**
 * Registry of stored objects and their owners. Every method that changes it commits on its own, so a
 * business rollback never forgets an object that may already have been written.
 */
public interface StoredFileRepository {

    /**
     * Registers an object before it is written.
     *
     * @throws io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException when a purge of
     *         the user has been accepted
     */
    void reserve(String objectKey, UUID userId);

    void markStored(String objectKey);

    /** The write failed without proving that no object was or will be created. */
    void markUncertain(String objectKey);

    /** Schedules deletion in the caller's transaction, so nothing is removed if it rolls back. */
    void markForDeletion(String objectKey, UUID userId);

    /** Schedules deletion of an object whose business transaction rolled back. */
    void discard(String objectKey);

    List<String> keysOf(UUID userId);

    /** Reservations and failed writes of the user that may still produce an object. */
    int countUnfinished(UUID userId);

    /** Treats unfinished entries older than the waiting limit as written, so cleanup can delete them. */
    int resolveUnfinished(UUID userId, java.time.LocalDateTime unresolvedBefore);

    int countUnresolved(UUID userId, java.time.LocalDateTime unresolvedBefore);

    List<String> findMarkedForDeletion(int limit);

    /** True when a resume of some other user points at the same object. */
    boolean isUsedByAnotherUser(String objectKey, UUID userId);

    /** True when a live resume version still points at the object. */
    boolean isReferenced(String objectKey);

    void forget(String objectKey);
}
