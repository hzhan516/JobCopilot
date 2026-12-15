package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.domain.user.entity.AccountWorkSummary;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AccountWorkRepositoryImpl implements AccountWorkRepository {

    private static final String SEND = "SEND";
    private static final String EXECUTE = "EXECUTE";
    private static final String UNRESOLVED = "(state = 'UNCERTAIN' OR started_at < ?)";

    private final JdbcTemplate jdbc;

    @Override
    public void openSend(String id, UUID userId) {
        open(id, userId, SEND);
    }

    @Override
    public void openExecution(String id, UUID userId) {
        open(id, userId, EXECUTE);
    }

    private void open(String id, UUID userId, String kind) {
        try {
            jdbc.update("INSERT INTO account_work (id, user_id, kind, state, started_at) "
                    + "VALUES (?, ?, ?, 'OPEN', ?)", id, userId.toString(), kind, LocalDateTime.now());
        } catch (DataIntegrityViolationException e) {
            if (AccountRestrictedException.caused(e)) {
                throw new AccountRestrictedException(e);
            }
            throw e;
        }
    }

    @Override
    public void close(String id) {
        jdbc.update("DELETE FROM account_work WHERE id = ?", id);
    }

    @Override
    public void markUncertain(String id) {
        jdbc.update("UPDATE account_work SET state = 'UNCERTAIN' WHERE id = ?", id);
    }

    @Override
    public boolean isStillPermitted(String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM account_work w WHERE w.id = ? "
                + "AND NOT EXISTS (SELECT 1 FROM account_purge p WHERE p.user_id = w.user_id))", Boolean.class, id));
    }

    @Override
    public AccountWorkSummary summarize(UUID userId, LocalDateTime unresolvedBefore) {
        return jdbc.queryForObject("SELECT count(*), count(*) FILTER (WHERE " + UNRESOLVED + ") "
                        + "FROM account_work WHERE user_id = ?",
                (row, index) -> new AccountWorkSummary(row.getInt(1), row.getInt(2)),
                unresolvedBefore, userId.toString());
    }

    @Override
    public int resolve(UUID userId, LocalDateTime unresolvedBefore) {
        return jdbc.update("DELETE FROM account_work WHERE user_id = ? AND " + UNRESOLVED,
                userId.toString(), unresolvedBefore);
    }

    @Override
    public Optional<UUID> resolveOwner(String userId, String resumeVersionId, String jobId, String conversationId) {
        List<String> owners = new ArrayList<>();
        if (userId != null) {
            owners.add(userId);
        }
        if (resumeVersionId != null) {
            owners.add(ownerWhere("SELECT g.user_id::text FROM resume_versions v JOIN resume_groups g "
                    + "ON g.id::text = v.group_id::text WHERE v.id::text = ?", resumeVersionId));
        }
        if (jobId != null) {
            owners.add(ownerWhere("SELECT user_id::text FROM jobs WHERE id::text = ?", jobId));
        }
        if (conversationId != null) {
            owners.add(ownerWhere("SELECT user_id::text FROM conversations WHERE id::text = ?", conversationId));
        }
        if (owners.isEmpty() || owners.contains(null) || owners.stream().distinct().count() != 1) {
            return Optional.empty();
        }
        return existingUser(owners.getFirst());
    }

    @Override
    public Optional<UUID> ownerOfMessage(String messageId) {
        return jdbc.query("SELECT coalesce(owner_user_id, outbox_owner(payload)) FROM outbox_message WHERE id = ?",
                        (row, index) -> Optional.ofNullable(row.getString(1)), messageId)
                .stream().flatMap(Optional::stream).findFirst().flatMap(AccountWorkRepositoryImpl::parse);
    }

    private String ownerWhere(String sql, String id) {
        return jdbc.queryForList(sql, String.class, id).stream().findFirst().orElse(null);
    }

    private Optional<UUID> existingUser(String id) {
        return parse(id).filter(user -> Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM users WHERE id = ?)", Boolean.class, user)));
    }

    private static Optional<UUID> parse(String id) {
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }
}
