package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Deletes in dependency order with plain SQL: most user-owned tables reference the user only by a plain id column,
 * so a single cascade cannot reach them.
 */
@Repository
@RequiredArgsConstructor
public class UserDataPurgerImpl implements UserDataPurger {

    private static final String RESUME_VERSION_IDS = """
            SELECT rv.id::text FROM resume_versions rv JOIN resume_groups g ON rv.group_id::text = g.id::text
            WHERE g.user_id::text = ?""";

    private final JdbcTemplate jdbc;

    @Override
    public List<String> resumeFileKeys(UUID userId) {
        return jdbc.queryForList("SELECT rv.storage_path FROM resume_versions rv JOIN resume_groups g "
                + "ON rv.group_id::text = g.id::text WHERE g.user_id::text = ? AND rv.storage_path IS NOT NULL",
                String.class, userId.toString());
    }

    @Override
    public List<String> conversationIds(UUID userId) {
        // Deleted ones too: their attachments and queued copies can outlive them.
        return jdbc.queryForList("SELECT id::text FROM conversations WHERE user_id::text = ? UNION "
                        + "SELECT entity_id FROM retired_entity WHERE user_id = ? AND kind = 'conversations'",
                String.class, userId.toString(), userId.toString());
    }

    @Override
    public Set<String> identifiers(UUID userId) {
        String id = userId.toString();
        Set<String> identifiers = new HashSet<>(conversationIds(userId));
        identifiers.addAll(jdbc.queryForList("SELECT id::text FROM jobs WHERE user_id::text = ?", String.class, id));
        identifiers.addAll(jdbc.queryForList("SELECT id::text FROM job_match_results WHERE user_id::text = ?",
                String.class, id));
        identifiers.addAll(jdbc.queryForList(RESUME_VERSION_IDS, String.class, id));
        identifiers.addAll(jdbc.queryForList("SELECT entity_id FROM retired_entity WHERE user_id = ?",
                String.class, id));
        identifiers.add(id);
        return identifiers;
    }

    @Override
    public void purge(UUID userId) {
        String id = userId.toString();
        jdbc.update("DELETE FROM outbox_message WHERE owner_user_id = ? OR (owner_user_id IS NULL "
                + "AND outbox_owner(payload) = ?)", id, id);
        jdbc.update("DELETE FROM stored_file WHERE user_id = ?", id);
        jdbc.update("DELETE FROM messages WHERE conversation_id IN (SELECT id::text FROM conversations "
                + "WHERE user_id::text = ?)", id);
        jdbc.update("DELETE FROM conversations WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM job_scores WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM job_match_results WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM application_trackings WHERE user_id::text = ?", id);
        // The training copy of submitted postings has no user column of its own.
        jdbc.update("DELETE FROM job_dataset WHERE source = 'USER_SUBMITTED' AND external_id IN "
                + "(SELECT id::text FROM jobs WHERE user_id::text = ? UNION "
                + "SELECT entity_id FROM retired_entity WHERE user_id = ? AND kind = 'jobs')", id, id);
        jdbc.update("DELETE FROM job_vectors WHERE job_id IN (SELECT id::text FROM jobs WHERE user_id::text = ?)", id);
        jdbc.update("DELETE FROM jobs WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM resume_vectors WHERE resume_version_id::text IN (" + RESUME_VERSION_IDS + ")", id);
        jdbc.update("DELETE FROM resume_versions WHERE id::text IN (" + RESUME_VERSION_IDS + ")", id);
        jdbc.update("DELETE FROM resume_groups WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_oauth_bindings WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_credentials WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_profiles WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM users WHERE id::text = ?", id);
        // Last: the deletions above record their own ids here.
        jdbc.update("DELETE FROM retired_entity WHERE user_id = ?", id);
    }
}
