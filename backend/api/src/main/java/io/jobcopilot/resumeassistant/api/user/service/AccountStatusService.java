package io.jobcopilot.resumeassistant.api.user.service;

/** Answers whether an account may still use tokens it was issued earlier. */
public interface AccountStatusService {

    /** @return true only for an existing account in the ACTIVE state */
    boolean isActive(String userId);
}
