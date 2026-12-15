package io.jobcopilot.resumeassistant.domain.shared.service;

/** Storage rules the application layer needs without knowing which storage backend is configured. */
public interface StorageReferencePolicy {

    /** @return true if the reference points at the configured storage backend */
    boolean isManagedReference(String reference);

    /** @return how long a generated download link stays valid */
    int presignedUrlExpirationHours();
}
