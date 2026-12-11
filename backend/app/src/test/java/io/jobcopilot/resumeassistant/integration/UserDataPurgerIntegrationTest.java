package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
@DisplayName("Permanent user data removal")
class UserDataPurgerIntegrationTest extends AbstractIntegrationTest {

    private static final List<String> USER_OWNED_TABLES = List.of("users", "user_profiles", "user_credentials",
            "user_oauth_bindings", "resume_groups", "jobs", "job_scores", "job_match_results",
            "application_trackings", "conversations");

    @Autowired
    private UserDataPurger purger;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID doomed = UUID.randomUUID();
    private final UUID bystander = UUID.randomUUID();

    @BeforeEach
    void skipGeneratedForeignKeys() {
        // The generated test schema adds foreign keys production does not have; rows are inserted loosely.
        jdbc.execute("SET LOCAL session_replication_role = replica");
        // Hibernate cannot generate the vector tables in this environment; only the referencing columns matter.
        jdbc.execute("CREATE TABLE IF NOT EXISTS resume_vectors (id VARCHAR(64) PRIMARY KEY, "
                + "resume_version_id VARCHAR(64) NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS job_vectors (id VARCHAR(64) PRIMARY KEY, "
                + "job_id VARCHAR(64) NOT NULL)");
        // Enum check constraints are irrelevant here; dropping them is rolled back with the test transaction.
        jdbc.queryForList("SELECT conrelid::regclass::text AS tbl, conname FROM pg_constraint "
                        + "WHERE contype = 'c' AND connamespace = 'public'::regnamespace")
                .forEach(c -> jdbc.execute("ALTER TABLE " + c.get("tbl") + " DROP CONSTRAINT " + c.get("conname")));
    }

    @Test
    @DisplayName("Removes everything the user owns, returns the file keys, and leaves other users untouched")
    void removesOnlyTheUsersData() {
        seed(doomed);
        seed(bystander);

        List<String> keys = purger.purge(doomed);

        assertThat(keys).containsExactlyInAnyOrder("resumes/" + doomed + "/cv.pdf",
                "conversations/conv-" + doomed + "/file.png");
        for (String table : USER_OWNED_TABLES) {
            assertThat(countFor(table, doomed)).as(table + " rows of the deleted user").isZero();
            assertThat(countFor(table, bystander)).as(table + " rows of the other user").isEqualTo(1);
        }
        assertThat(count("messages", "conversation_id", "conv-" + doomed)).isZero();
        assertThat(count("messages", "conversation_id", "conv-" + bystander)).isEqualTo(1);
        assertThat(count("job_vectors", "job_id", "job-" + doomed)).isZero();
        assertThat(count("job_vectors", "job_id", "job-" + bystander)).isEqualTo(1);
        assertThat(count("resume_versions", "group_id", groupId(doomed.toString()))).isZero();
        assertThat(count("resume_vectors", "resume_version_id", versionId(doomed.toString()))).isZero();
    }

    private static String groupId(String user) {
        return UUID.nameUUIDFromBytes(("group-" + user).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private static String versionId(String user) {
        return UUID.nameUUIDFromBytes(("version-" + user).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private void seed(UUID user) {
        String u = user.toString();
        insert("users", Map.of("id", u, "email", u + "@example.com", "auth_provider", "EMAIL", "role", "JOB_SEEKER",
                "status", "ACTIVE"));
        insert("user_profiles", Map.of("user_id", u));
        insert("user_credentials", Map.of("user_id", u, "credential_type", "PASSWORD"));
        insert("user_oauth_bindings", Map.of("user_id", u, "provider", "GOOGLE"));
        insert("resume_groups", Map.of("id", groupId(u), "user_id", u));
        insert("resume_versions", Map.of("id", versionId(u), "group_id", groupId(u),
                "storage_path", "resumes/" + u + "/cv.pdf"));
        insert("resume_vectors", Map.of("id", "rv-" + u, "resume_version_id", versionId(u)));
        insert("jobs", Map.of("id", "job-" + u, "user_id", u));
        insert("job_vectors", Map.of("id", "jv-" + u, "job_id", "job-" + u));
        insert("job_scores", Map.of("id", "js-" + u, "user_id", u));
        insert("job_match_results", Map.of("id", "jm-" + u, "user_id", u));
        insert("application_trackings", Map.of("id", "at-" + u, "user_id", u));
        insert("conversations", Map.of("id", "conv-" + u, "user_id", u));
        insert("messages", Map.of("id", "msg-" + u, "conversation_id", "conv-" + u, "role", "USER",
                "file_url", "https://minio.example.com/bucket/conversations/conv-" + u + "/file.png?X-Amz=1"));
    }

    /** Inserts a row, filling every other required column with a harmless value of the right type. */
    private void insert(String table, Map<String, String> values) {
        List<Map<String, Object>> columns = jdbc.queryForList(
                "SELECT column_name, data_type, is_nullable, column_default FROM information_schema.columns "
                        + "WHERE table_schema = 'public' AND table_name = ?", table);
        java.util.LinkedHashMap<String, Object> row = new java.util.LinkedHashMap<>();
        for (Map<String, Object> column : columns) {
            String name = (String) column.get("column_name");
            String type = (String) column.get("data_type");
            if (values.containsKey(name)) {
                row.put(name, typed(type, values.get(name)));
            } else if ("NO".equals(column.get("is_nullable")) && column.get("column_default") == null) {
                row.put(name, filler(type));
            }
        }
        String names = String.join(",", row.keySet());
        String marks = String.join(",", java.util.Collections.nCopies(row.size(), "?"));
        jdbc.update("INSERT INTO " + table + " (" + names + ") VALUES (" + marks + ")", row.values().toArray());
    }

    /** UUID columns get a stable UUID derived from the readable id, so references still line up. */
    private static Object typed(String type, String value) {
        if (!"uuid".equals(type)) {
            return value;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAUuid) {
            return UUID.nameUUIDFromBytes(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static Object filler(String type) {
        return switch (type) {
            case "uuid" -> UUID.randomUUID();
            case "integer", "bigint", "smallint" -> 0;
            case "boolean" -> false;
            case "numeric", "double precision", "real" -> 0;
            case "timestamp without time zone", "timestamp with time zone" -> java.sql.Timestamp.valueOf(
                    java.time.LocalDateTime.now());
            case "jsonb", "json" -> "{}";
            default -> "x";
        };
    }

    private long countFor(String table, UUID user) {
        String column = table.equals("users") ? "id" : "user_id";
        return count(table, column, user.toString());
    }

    private long count(String table, String column, String value) {
        String type = jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE "
                + "table_schema = 'public' AND table_name = ? AND column_name = ?", String.class, table, column);
        Long n = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + "::text = ?",
                Long.class, typed(type, value).toString());
        return n == null ? 0 : n;
    }
}
