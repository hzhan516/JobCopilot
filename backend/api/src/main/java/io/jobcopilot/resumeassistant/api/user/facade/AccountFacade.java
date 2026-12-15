package io.jobcopilot.resumeassistant.api.user.facade;

import io.jobcopilot.resumeassistant.api.user.dto.response.PurgeProgressResponse;

import java.util.Optional;
import java.util.UUID;

/** Self-service account operations. */
public interface AccountFacade {

    /**
     * Accepts a permanent self-service deletion. The caller must type their own email address to confirm, and
     * administrators cannot delete themselves. Acceptance restricts the account at once; the data is removed
     * afterwards and {@code progressToken} is the only way to follow it.
     */
    void deleteOwnAccount(UUID userId, String emailConfirmation, String progressToken);

    Optional<PurgeProgressResponse> progress(String progressToken);

    /** False until an operator has enabled permanent deletion. */
    boolean purgeAvailable();
}
