package io.jobcopilot.resumeassistant.application.user;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;

/** Operator settings of account purges. */
@Component
public class AccountPurgeSettings {

    private final boolean enabled;
    private final Duration retryBase;
    private final Duration uncertainAfter;

    public AccountPurgeSettings(@Value("${app.account-purge.enabled:false}") boolean enabled,
                                @Value("${app.account-purge.retry-base:PT30S}") Duration retryBase,
                                @Value("${app.account-purge.uncertain-after:PT10M}") Duration uncertainAfter,
                                @Value("${app.internal-api-key:}") String internalApiKey) {
        if (enabled && internalApiKey.isBlank()) {
            throw new IllegalStateException("ACCOUNT_PURGE_ENABLED requires INTERNAL_API_KEY: the AI service "
                    + "asks the backend whether it may still work for an account.");
        }
        this.enabled = enabled;
        this.retryBase = retryBase;
        this.uncertainAfter = uncertainAfter;
    }

    /** New purges are accepted only once an operator has verified every replica is current. */
    public boolean enabled() {
        return enabled;
    }

    public Duration retryBase() {
        return retryBase;
    }

    /** Work started before this instant is no longer expected to finish by itself. */
    public LocalDateTime unresolvedBefore(LocalDateTime now) {
        return now.minus(uncertainAfter);
    }
}
