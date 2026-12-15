package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.InputStream;
import java.util.UUID;

/** Writes user files so that every object has a committed owner before it can exist. */
@Component
@RequiredArgsConstructor
public class TrackedFileStore {

    private final StoredFileRepository files;
    private final FileStorageService storage;

    public void upload(String objectKey, UUID userId, InputStream content, long size, String contentType) {
        files.reserve(objectKey, userId);
        try {
            storage.upload(objectKey, content, size, contentType);
        } catch (RuntimeException e) {
            files.markUncertain(objectKey);
            throw e;
        }
        files.markStored(objectKey);
        discardOnRollback(objectKey);
    }

    /** Removes an upload that nothing ended up referring to. */
    public void discard(String objectKey) {
        files.discard(objectKey);
    }

    /** Discards the object if the surrounding transaction is rolled back. No-op outside one. */
    public void discardOnRollback(String objectKey) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    files.discard(objectKey);
                }
            }
        });
    }
}
