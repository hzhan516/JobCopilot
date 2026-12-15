package io.jobcopilot.resumeassistant.application.user;

/** Cleanup found something it must not decide by itself; an operator has to look. */
class PurgeBlockedException extends RuntimeException {

    private final String reason;

    PurgeBlockedException(String reason) {
        super(reason);
        this.reason = reason;
    }

    String reason() {
        return reason;
    }
}
