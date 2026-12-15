package io.jobcopilot.resumeassistant.domain.user.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

/** A permanent account deletion that is refused; reported to the caller as a bad request. */
public class AccountDeletionException extends LocalizedException {

    public AccountDeletionException(String messageKey) {
        super(messageKey);
    }
}
