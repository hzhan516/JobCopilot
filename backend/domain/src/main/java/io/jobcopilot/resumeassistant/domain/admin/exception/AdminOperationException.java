package io.jobcopilot.resumeassistant.domain.admin.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

/** An administrative change the console refuses. */
public class AdminOperationException extends LocalizedException {

    /** Stable business codes returned to the console. */
    public enum Reason {
        /** The request itself is not allowed. */
        REFUSED,
        /** The account changed since the caller read it. */
        CONFLICT,
        /** The caller is no longer an active administrator. */
        FORBIDDEN
    }

    private final Reason reason;

    public AdminOperationException(String messageKey, Object... args) {
        this(Reason.REFUSED, messageKey, args);
    }

    public AdminOperationException(Reason reason, String messageKey, Object... args) {
        super(messageKey, args);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
