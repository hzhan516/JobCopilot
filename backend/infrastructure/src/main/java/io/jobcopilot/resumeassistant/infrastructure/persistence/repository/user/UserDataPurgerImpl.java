package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.user;

import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Deletes in dependency order with plain SQL: most user-owned tables reference the user only by a plain id column,
 * so a single cascade cannot reach them.
 */
@Repository
@RequiredArgsConstructor
public class UserDataPurgerImpl implements UserDataPurger {

    private static final String ATTACHMENT_MARKER = "conversations/";

    private static final String RESUME_VERSION_IDS = """
            SELECT rv.id::text FROM resume_versions rv JOIN resume_groups g ON rv.group_id::text = g.id::text
            WHERE g.user_id::text = ?""";

    private final JdbcTemplate jdbc;

    @Override
    public List<String> purge(UUID userId) {
        String id = userId.toString();
        List<String> keys = new ArrayList<>(resumeFileKeys(id));
        keys.addAll(attachmentKeys(id));

        jdbc.update("DELETE FROM messages WHERE conversation_id IN (SELECT id::text FROM conversations "
                + "WHERE user_id::text = ?)", id);
        jdbc.update("DELETE FROM conversations WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM job_scores WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM job_match_results WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM application_trackings WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM job_vectors WHERE job_id IN (SELECT id::text FROM jobs WHERE user_id::text = ?)", id);
        jdbc.update("DELETE FROM jobs WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM resume_vectors WHERE resume_version_id::text IN (" + RESUME_VERSION_IDS + ")", id);
        jdbc.update("DELETE FROM resume_versions WHERE id::text IN (" + RESUME_VERSION_IDS + ")", id);
        jdbc.update("DELETE FROM resume_groups WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_oauth_bindings WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_credentials WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM user_profiles WHERE user_id::text = ?", id);
        jdbc.update("DELETE FROM users WHERE id::text = ?", id);
        return keys;
    }

    private List<String> resumeFileKeys(String userId) {
        return jdbc.queryForList("SELECT rv.storage_path FROM resume_versions rv JOIN resume_groups g "
                + "ON rv.group_id::text = g.id::text WHERE g.user_id::text = ? AND rv.storage_path IS NOT NULL",
                String.class, userId);
    }

    /** Attachment links are presigned URLs or local download links; the object key is the part after the marker. */
    private List<String> attachmentKeys(String userId) {
        return jdbc.queryForList("SELECT m.file_url FROM messages m JOIN conversations c "
                + "ON m.conversation_id = c.id::text WHERE c.user_id::text = ? AND m.file_url IS NOT NULL",
                String.class, userId).stream()
                .map(UserDataPurgerImpl::keyOf)
                .filter(key -> !key.isEmpty())
                .toList();
    }

    private static String keyOf(String url) {
        String decoded = URLDecoder.decode(url, StandardCharsets.UTF_8);
        int start = decoded.indexOf(ATTACHMENT_MARKER);
        if (start < 0) {
            return "";
        }
        int end = decoded.length();
        for (char separator : new char[]{'?', '&'}) {
            int at = decoded.indexOf(separator, start);
            if (at >= 0) {
                end = Math.min(end, at);
            }
        }
        return decoded.substring(start, end);
    }
}
