package io.jobcopilot.resumeassistant.api.user.facade;

import java.util.UUID;

/** Self-service account operations. */
public interface AccountFacade {

    /**
     * Permanent self-service deletion. The caller must type their own email address to confirm, and
     * administrators cannot delete themselves. While permanent deletion is paused, a confirmed request is
     * refused and nothing is removed.
     */
    void deleteOwnAccount(UUID userId, String emailConfirmation);
}
