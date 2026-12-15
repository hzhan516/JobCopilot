package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.shared;

import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public class StoredFileRepositoryImpl implements StoredFileRepository {

    private static final String RESERVED = "RESERVED";
    private static final String STORED = "STORED";
    private static final String UNCERTAIN = "UNCERTAIN";
    private static final String DELETING = "DELETING";
    private static final String UNFINISHED = "user_id = ? AND state IN ('RESERVED', 'UNCERTAIN')";
    private static final String UNRESOLVED = UNFINISHED + " AND (state = 'UNCERTAIN' OR updated_at < ?)";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate ownTransaction;

    public StoredFileRepositoryImpl(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.ownTransaction = new TransactionTemplate(transactions);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void reserve(String objectKey, UUID userId) {
        try {
            ownTransaction.executeWithoutResult(status -> jdbc.update("INSERT INTO stored_file "
                            + "(object_key, user_id, state, updated_at) VALUES (?, ?, ?, ?)",
                    objectKey, userId.toString(), RESERVED, LocalDateTime.now()));
        } catch (DataIntegrityViolationException e) {
            if (AccountRestrictedException.caused(e)) {
                throw new AccountRestrictedException(e);
            }
            throw e;
        }
    }

    @Override
    public void markStored(String objectKey) {
        setState(objectKey, STORED);
    }

    @Override
    public void markUncertain(String objectKey) {
        setState(objectKey, UNCERTAIN);
    }

    @Override
    public void discard(String objectKey) {
        setState(objectKey, DELETING);
    }

    private void setState(String objectKey, String state) {
        ownTransaction.executeWithoutResult(status -> jdbc.update(
                "UPDATE stored_file SET state = ?, updated_at = ? WHERE object_key = ?",
                state, LocalDateTime.now(), objectKey));
    }

    @Override
    public void markForDeletion(String objectKey, UUID userId) {
        LocalDateTime now = LocalDateTime.now();
        int updated = jdbc.update("UPDATE stored_file SET state = ?, updated_at = ? WHERE object_key = ?",
                DELETING, now, objectKey);
        if (updated == 0) {
            jdbc.update("INSERT INTO stored_file (object_key, user_id, state, updated_at) VALUES (?, ?, ?, ?)",
                    objectKey, userId.toString(), DELETING, now);
        }
    }

    @Override
    public List<String> keysOf(UUID userId) {
        return jdbc.queryForList("SELECT object_key FROM stored_file WHERE user_id = ?", String.class,
                userId.toString());
    }

    @Override
    public int countUnfinished(UUID userId) {
        return jdbc.queryForObject("SELECT count(*) FROM stored_file WHERE " + UNFINISHED, Integer.class,
                userId.toString());
    }

    @Override
    public int countUnresolved(UUID userId, LocalDateTime unresolvedBefore) {
        return jdbc.queryForObject("SELECT count(*) FROM stored_file WHERE " + UNRESOLVED, Integer.class,
                userId.toString(), unresolvedBefore);
    }

    @Override
    public int resolveUnfinished(UUID userId, LocalDateTime unresolvedBefore) {
        return jdbc.update("UPDATE stored_file SET state = 'STORED' WHERE " + UNRESOLVED,
                userId.toString(), unresolvedBefore);
    }

    @Override
    public List<String> findMarkedForDeletion(int limit) {
        return jdbc.queryForList("SELECT object_key FROM stored_file WHERE state = ? ORDER BY updated_at LIMIT ?",
                String.class, DELETING, limit);
    }

    @Override
    public boolean isUsedByAnotherUser(String objectKey, UUID userId) {
        String id = userId.toString();
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM resume_versions v "
                        + "JOIN resume_groups g ON g.id::text = v.group_id::text "
                        + "WHERE v.storage_path = ? AND g.user_id::text <> ?) "
                        + "OR EXISTS (SELECT 1 FROM stored_file WHERE object_key = ? AND user_id <> ?)",
                Boolean.class, objectKey, id, objectKey, id));
    }

    @Override
    public boolean isReferenced(String objectKey) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM resume_versions WHERE storage_path = ?)", Boolean.class, objectKey));
    }

    @Override
    public void forget(String objectKey) {
        jdbc.update("DELETE FROM stored_file WHERE object_key = ?", objectKey);
    }
}
