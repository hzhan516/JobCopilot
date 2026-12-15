package io.jobcopilot.resumeassistant.api.user.service;

import java.util.Optional;

/** Answers whether an account may still use tokens it was issued earlier. */
public interface AccountStatusService {

    /** @return the current role of an existing ACTIVE account, otherwise empty */
    Optional<String> activeRole(String userId);
}
