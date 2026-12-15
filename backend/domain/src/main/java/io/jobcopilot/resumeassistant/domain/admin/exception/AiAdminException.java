package io.jobcopilot.resumeassistant.domain.admin.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

import java.util.Locale;

/** An AI service management call that did not succeed, with the reason an administrator can act on. */
public class AiAdminException extends LocalizedException {

    /** Stable business codes returned to the console; renaming one breaks its translations. */
    public enum Reason {
        UNKNOWN_QUEUE,
        NOT_FOUND,
        REJECTED,
        CONFLICT,
        SERVICE_AUTH_FAILED,
        UPSTREAM_ERROR,
        UNAVAILABLE,
        TIMEOUT
    }

    private final Reason reason;

    public AiAdminException(Reason reason, Object... args) {
        super("admin.ai.error." + reason.name().toLowerCase(Locale.ROOT), args);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
