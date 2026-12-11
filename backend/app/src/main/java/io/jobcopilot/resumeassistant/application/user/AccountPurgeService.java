package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

/** Deletes a user's rows in the caller's transaction and their stored files once that transaction commits. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountPurgeService {

    private final UserDataPurger purger;
    private final FileStorageService fileStorage;

    public void purge(UUID userId) {
        List<String> keys = purger.purge(userId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // Files are removed only after the rows are really gone, so a rollback never loses files.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deleteFiles(userId, keys);
                }
            });
        } else {
            deleteFiles(userId, keys);
        }
    }

    private void deleteFiles(UUID userId, List<String> keys) {
        for (String key : keys) {
            try {
                fileStorage.delete(key);
            } catch (RuntimeException e) {
                // The account is already gone; report the orphaned file instead of failing the deletion.
                log.warn("Could not delete stored file of removed user {}: {}", userId, key, e);
            }
        }
    }
}
