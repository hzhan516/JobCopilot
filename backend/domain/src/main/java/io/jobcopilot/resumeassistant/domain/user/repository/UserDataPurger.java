package io.jobcopilot.resumeassistant.domain.user.repository;

import java.util.List;
import java.util.UUID;

/** Permanently removes a user and everything the user owns. */
public interface UserDataPurger {

    /**
     * Deletes the user's rows (conversations, jobs, resumes, scores, trackings, vectors, credentials, profile
     * and the user itself) in the current transaction.
     *
     * @return storage object keys of the user's files; the caller deletes them once the transaction has committed
     */
    List<String> purge(UUID userId);
}
