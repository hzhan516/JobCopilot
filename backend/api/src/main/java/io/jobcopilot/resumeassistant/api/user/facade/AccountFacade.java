package io.jobcopilot.resumeassistant.api.user.facade;

import java.util.UUID;

/** Self-service account operations. */
public interface AccountFacade {

    /**
     * Permanently deletes the caller's account and all of its data. The caller must type their own email
     * address to confirm; administrators cannot delete themselves.
     */
    void deleteOwnAccount(UUID userId, String emailConfirmation);
}
