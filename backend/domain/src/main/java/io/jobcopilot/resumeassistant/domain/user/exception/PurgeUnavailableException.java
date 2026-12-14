package io.jobcopilot.resumeassistant.domain.user.exception;

import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;

/** An authorized permanent deletion that is refused while permanent deletion is paused; nothing was removed. */
public class PurgeUnavailableException extends LocalizedException {

    public PurgeUnavailableException() {
        super("account.purge.unavailable");
    }
}
