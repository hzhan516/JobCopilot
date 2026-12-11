package io.jobcopilot.resumeassistant.domain.admin.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

/** An administrative change the console refuses; reported to the caller as a bad request. */
public class AdminOperationException extends LocalizedException {

    public AdminOperationException(String messageKey, Object... args) {
        super(messageKey, args);
    }
}
