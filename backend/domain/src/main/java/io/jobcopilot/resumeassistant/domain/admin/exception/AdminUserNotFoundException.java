package io.jobcopilot.resumeassistant.domain.admin.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

/** The administered user does not exist (for example, already permanently deleted); reported as 404. */
public class AdminUserNotFoundException extends LocalizedException {

    public AdminUserNotFoundException() {
        super("admin.user.not.found");
    }
}
