package io.jobcopilot.resumeassistant.domain.user.repository;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Reads what identifies a user's data and finally removes it. */
public interface UserDataPurger {

    /** Keys stored with the user's resume versions. */
    List<String> resumeFileKeys(UUID userId);

    List<String> conversationIds(UUID userId);

    /** The user id and the ids of the user's conversations, jobs, resume versions and match results. */
    Set<String> identifiers(UUID userId);

    /**
     * Deletes the user's rows (conversations, jobs, resumes, scores, trackings, vectors, commands, file
     * registry, credentials, profile and the user itself) in the current transaction.
     */
    void purge(UUID userId);
}
