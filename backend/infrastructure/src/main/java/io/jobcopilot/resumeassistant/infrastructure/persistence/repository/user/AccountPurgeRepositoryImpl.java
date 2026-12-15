package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.domain.user.entity.AccountPurge;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.types.enums.PurgeState;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AccountPurgeRepositoryImpl implements AccountPurgeRepository {

    private static final RowMapper<AccountPurge> TASK = (row, index) -> new AccountPurge(
            UUID.fromString(row.getString("user_id")),
            PurgeOrigin.valueOf(row.getString("origin")),
            PurgeState.valueOf(row.getString("state")),
            time(row.getTimestamp("requested_at")),
            time(row.getTimestamp("completed_at")),
            row.getString("pending_reason"),
            row.getInt("attempts"));

    private final JdbcTemplate jdbc;

    @Override
    public boolean accept(UUID userId, PurgeOrigin origin) {
        // FOR UPDATE conflicts with the key share lock of the write fence; a plain status update would not.
        jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", userId);
        LocalDateTime now = LocalDateTime.now();
        int created = jdbc.update("INSERT INTO account_purge (user_id, origin, state, requested_at, "
                        + "next_attempt_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT (user_id) DO NOTHING",
                userId.toString(), origin.name(), PurgeState.ACCEPTED.name(), now, now);
        if (created == 0) {
            return false;
        }
        jdbc.update("UPDATE users SET status = 'DELETED', version = version + 1, updated_at = ? "
                + "WHERE id = ? AND status <> 'DELETED'", now, userId);
        return true;
    }

    @Override
    public void attachProgressToken(UUID userId, String tokenHash, LocalDateTime expiresAt) {
        jdbc.update("UPDATE account_purge SET progress_token_hash = ?, progress_expires_at = ? WHERE user_id = ?",
                tokenHash, expiresAt, userId.toString());
    }

    @Override
    public Optional<AccountPurge> find(UUID userId) {
        return jdbc.query("SELECT * FROM account_purge WHERE user_id = ?", TASK, userId.toString())
                .stream().findFirst();
    }

    @Override
    public Optional<AccountPurge> findByProgressToken(String tokenHash, LocalDateTime now) {
        return jdbc.query("SELECT * FROM account_purge WHERE progress_token_hash = ? AND progress_expires_at > ?",
                TASK, tokenHash, now).stream().findFirst();
    }

    @Override
    public List<AccountPurge> list(int limit) {
        return jdbc.query("SELECT * FROM account_purge ORDER BY state = 'PURGED', requested_at DESC LIMIT ?",
                TASK, limit);
    }

    @Override
    public Optional<AccountPurge> claimDue(String claimId, LocalDateTime now, LocalDateTime claimedUntil) {
        return jdbc.query("UPDATE account_purge SET claim_id = ?, claimed_until = ?, "
                        + "state = CASE WHEN state = 'NEEDS_VERIFICATION' THEN state ELSE 'CLEANING' END "
                        + "WHERE user_id = (SELECT user_id FROM account_purge WHERE state <> 'PURGED' "
                        + "AND next_attempt_at <= ? AND (claimed_until IS NULL OR claimed_until < ?) "
                        + "ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *",
                TASK, claimId, claimedUntil, now, now).stream().findFirst();
    }

    @Override
    public boolean release(UUID userId, String claimId, PurgeState state, String reason, int attempts,
                           LocalDateTime nextAttemptAt) {
        return jdbc.update("UPDATE account_purge SET state = ?, pending_reason = ?, attempts = ?, "
                        + "next_attempt_at = ?, claim_id = NULL, claimed_until = NULL "
                        + "WHERE user_id = ? AND claim_id = ?",
                state.name(), reason, attempts, nextAttemptAt, userId.toString(), claimId) == 1;
    }

    @Override
    public boolean complete(UUID userId, String claimId, LocalDateTime now) {
        return jdbc.update("UPDATE account_purge SET state = 'PURGED', completed_at = ?, pending_reason = NULL, "
                        + "next_attempt_at = NULL, claim_id = NULL, claimed_until = NULL "
                        + "WHERE user_id = ? AND claim_id = ?", now, userId.toString(), claimId) == 1;
    }

    @Override
    public void retryNow(UUID userId) {
        jdbc.update("UPDATE account_purge SET attempts = 0, next_attempt_at = ? "
                + "WHERE user_id = ? AND state <> 'PURGED'", LocalDateTime.now(), userId.toString());
    }

    @Override
    public int deleteCompletedBefore(LocalDateTime cutoff) {
        return jdbc.update("DELETE FROM account_purge WHERE state = 'PURGED' AND completed_at < ?", cutoff);
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
