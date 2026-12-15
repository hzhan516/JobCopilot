package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.user.entity.AccountPurge;
import io.jobcopilot.resumeassistant.domain.user.entity.AccountWorkSummary;
import io.jobcopilot.resumeassistant.domain.user.exception.QueueSweepBusyException;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import io.jobcopilot.resumeassistant.types.enums.PurgeState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Drives accepted purges to completion. The database claim keeps replicas exclusive; a task is complete only
 * when no work of the account is open and every controlled copy has been removed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountPurgeWorker {

    private static final int TASKS_PER_PASS = 10;
    private static final int FILES_PER_PASS = 100;
    private static final int MAX_ATTEMPTS = 10;
    private static final Duration CLAIM = Duration.ofMinutes(10);
    private static final Duration MAX_BACKOFF = Duration.ofHours(1);
    /** How long a finished task stays as audit evidence; it names no person once the user row is gone. */
    private static final Duration COMPLETED_RETENTION = Duration.ofDays(90);

    private final AccountPurgeRepository purges;
    private final AccountWorkRepository works;
    private final StoredFileRepository files;
    private final FileStorageService storage;
    private final UserDataPurger purger;
    private final AccountDataCleaner cleaner;
    private final AccountPurgeSettings settings;
    private final TransactionTemplate transactions;

    @Scheduled(fixedDelayString = "${app.account-purge.poll-interval-ms:5000}")
    public void run() {
        for (int processed = 0; processed < TASKS_PER_PASS; processed++) {
            String claimId = UUID.randomUUID().toString();
            LocalDateTime now = LocalDateTime.now();
            Optional<AccountPurge> task = purges.claimDue(claimId, now, now.plus(CLAIM));
            if (task.isEmpty()) {
                break;
            }
            process(task.get(), claimId);
        }
        deleteMarkedFiles();
        purges.deleteCompletedBefore(LocalDateTime.now().minus(COMPLETED_RETENTION));
    }

    private void process(AccountPurge task, String claimId) {
        UUID userId = task.userId();
        try {
            if (!waitForWork(task, claimId)) {
                cleaner.removeExternalCopies(userId);
                removeRows(userId, claimId);
                log.info("Account purge completed: userId={}", userId);
            }
        } catch (QueueSweepBusyException busy) {
            // Another account's turn at the queues, not a failed attempt.
            log.debug("Queues are busy, purge waits: userId={}", userId, busy);
            purges.release(userId, claimId, PurgeState.RETRY_WAIT, "WORK_IN_FLIGHT", task.attempts(),
                    LocalDateTime.now().plus(settings.retryBase()));
        } catch (PurgeBlockedException blocked) {
            log.warn("Account purge needs verification: userId={}, reason={}", userId, blocked.reason());
            purges.release(userId, claimId, PurgeState.NEEDS_VERIFICATION, blocked.reason(), task.attempts(), null);
        } catch (RuntimeException e) {
            retryLater(task, claimId, e);
        }
    }

    /** @return true when work of the account is still open and the task was put back */
    private boolean waitForWork(AccountPurge task, String claimId) {
        UUID userId = task.userId();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime unresolvedBefore = settings.unresolvedBefore(now);
        AccountWorkSummary work = works.summarize(userId, unresolvedBefore);
        int unfinished = work.open() + files.countUnfinished(userId);
        if (unfinished == 0) {
            return false;
        }
        // Waiting is not an attempt, and waiting long never turns into success.
        boolean unresolved = work.unresolved() + files.countUnresolved(userId, unresolvedBefore) > 0;
        purges.release(userId, claimId, unresolved ? PurgeState.NEEDS_VERIFICATION : PurgeState.RETRY_WAIT,
                unresolved ? "UNRESOLVED_WORK" : "WORK_IN_FLIGHT", task.attempts(), now.plus(settings.retryBase()));
        return true;
    }

    private void removeRows(UUID userId, String claimId) {
        transactions.executeWithoutResult(status -> {
            purger.purge(userId);
            if (!purges.complete(userId, claimId, LocalDateTime.now())) {
                throw new IllegalStateException("The purge claim was lost");
            }
        });
    }

    private void retryLater(AccountPurge task, String claimId, RuntimeException failure) {
        int attempts = task.attempts() + 1;
        boolean exhausted = attempts >= MAX_ATTEMPTS;
        log.error("Account purge attempt failed: userId={}, attempt={}", task.userId(), attempts, failure);
        Duration backoff = settings.retryBase().multipliedBy(1L << Math.min(attempts - 1, 16));
        LocalDateTime next = exhausted ? null
                : LocalDateTime.now().plus(backoff.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff);
        purges.release(task.userId(), claimId, exhausted ? PurgeState.NEEDS_VERIFICATION : PurgeState.RETRY_WAIT,
                exhausted ? "RETRIES_EXHAUSTED" : "CLEANUP_FAILED", attempts, next);
    }

    /** Files whose business rows were deleted, or whose upload rolled back. */
    private void deleteMarkedFiles() {
        for (String key : files.findMarkedForDeletion(FILES_PER_PASS)) {
            try {
                if (!files.isReferenced(key)) {
                    storage.delete(key);
                }
                if (files.isReferenced(key)) {
                    files.markStored(key);
                } else if (!storage.exists(key)) {
                    files.forget(key);
                }
            } catch (RuntimeException e) {
                // The row stays marked, so the next pass tries again.
                // The key is not logged: it contains the user's own file name.
                log.warn("Could not delete a stored file yet", e);
            }
        }
    }
}
