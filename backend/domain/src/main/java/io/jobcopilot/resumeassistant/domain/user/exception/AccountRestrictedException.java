package io.jobcopilot.resumeassistant.domain.user.exception;

/** A write was refused because a purge of the account has been accepted. */
public class AccountRestrictedException extends RuntimeException {

    /** The message the database fence raises. */
    public static final String MARKER = "account_purge_restricted";

    public AccountRestrictedException(Throwable cause) {
        super(MARKER, cause);
    }

    /** True when this failure, or any of its causes, is a refusal by the fence. */
    public static boolean caused(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().contains(MARKER)) {
                return true;
            }
        }
        return false;
    }
}
