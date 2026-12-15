package io.jobcopilot.resumeassistant.domain.shared.port;

import java.util.Set;

/** Removes queued and dead-lettered messages that name one of a user's identifiers. */
public interface BrokerPurgePort {

    /** @throws IllegalStateException when a queue could not be inspected completely */
    int removeMessagesNaming(Set<String> identifiers);
}
