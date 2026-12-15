package io.jobcopilot.resumeassistant.configuration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Verifies the minimum PostgreSQL schema required by the durable AI Chat flow.
 * This operational guard belongs to the composition root and does not move
 * persistence concerns into the Conversation domain.
 */
@Component("aiChatSchema")
public class AiChatSchemaHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(AiChatSchemaHealthIndicator.class);

    private static final String MISSING_OBJECTS_SQL = """
            WITH required_columns(table_name, column_name) AS (
                VALUES
                    ('dynamic_config', 'config_key'),
                    ('dynamic_config', 'updated_by'),
                    ('admin_audit_log', 'admin_user_id'),
                    ('job_vectors', 'title'),
                    ('job_vectors', 'description'),
                    ('job_vectors', 'requirements'),
                    ('job_vectors', 'raw_content'),
                    ('job_vectors', 'source_file'),
                    ('job_vectors', 'model_version'),
                    ('conversations', 'context_tokens'),
                    ('conversations', 'total_tokens_used'),
                    ('conversations', 'context_summary'),
                    ('conversations', 'compacted_through_sequence'),
                    ('conversations', 'compaction_request_id'),
                    ('conversations', 'ai_reply_request_id'),
                    ('conversations', 'ai_reply_status'),
                    ('conversations', 'ai_reply_error_code'),
                    ('conversations', 'ai_reply_started_at'),
                    ('conversations', 'ai_reply_completed_at'),
                    ('conversations', 'ai_reply_user_message_sequence'),
                    ('conversations', 'ai_reply_assistant_message_sequence'),
                    ('outbox_message', 'attempt_count'),
                    ('outbox_message', 'next_attempt_at'),
                    ('outbox_message', 'last_error_code'),
                    ('outbox_message', 'locked_at'),
                    ('outbox_message', 'worker_id'),
                    ('admin_audit_log', 'details'),
                    ('operational_error_events', 'attempt_id'),
                    ('outbox_message', 'owner_user_id'),
                    ('outbox_message', 'claim_id'),
                    ('account_purge', 'progress_token_hash'),
                    ('account_work', 'state'),
                    ('stored_file', 'state'),
                    ('retired_entity', 'entity_id'),
                    ('retired_entity', 'user_id'),
                    ('retired_entity', 'kind')
            ), required_triggers(table_name, trigger_name) AS (
                -- Without its fences a purge would not stop late writers.
                SELECT name, 'trg_' || name || '_purge_fence' FROM unnest(ARRAY[
                    'users', 'user_profiles', 'user_credentials', 'user_oauth_bindings', 'resume_groups',
                    'resume_versions', 'resume_vectors', 'jobs', 'job_vectors', 'job_scores', 'job_match_results',
                    'conversations', 'messages', 'application_trackings', 'account_work', 'stored_file',
                    'job_dataset']) AS name
                UNION ALL
                -- Without these a purge would miss copies of what the user deleted earlier.
                SELECT name, 'trg_' || name || '_retired' FROM unnest(ARRAY[
                    'resume_groups', 'resume_versions', 'jobs', 'job_match_results', 'conversations']) AS name
                UNION ALL VALUES ('outbox_message', 'trg_outbox_attribute')
            ), required_indexes(index_name) AS (
                VALUES
                    ('idx_conversations_ai_reply_pending'),
                    ('idx_outbox_due'),
                    ('idx_outbox_stale_processing'),
                    ('idx_operational_error_occurred'),
                    ('uk_operational_error_attempt'),
                    ('idx_audit_log_admin'),
                    ('idx_audit_log_created'),
                    ('idx_job_vectors_fts'),
                    ('uk_account_purge_token')
            ), history_references(table_name, column_name) AS (
                -- A user's deletion must null these references instead of failing or removing history.
                VALUES
                    ('admin_audit_log', 'admin_user_id'),
                    ('dynamic_config', 'updated_by')
            )
            SELECT 'column:' || required.table_name || '.' || required.column_name
            FROM required_columns required
            LEFT JOIN information_schema.columns actual
              ON actual.table_schema = 'public'
             AND actual.table_name = required.table_name
             AND actual.column_name = required.column_name
            WHERE actual.column_name IS NULL
            UNION ALL
            SELECT 'index:' || required.index_name
            FROM required_indexes required
            LEFT JOIN pg_indexes actual
              ON actual.schemaname = 'public'
             AND actual.indexname = required.index_name
            WHERE actual.indexname IS NULL
            UNION ALL
            SELECT 'trigger:' || required.trigger_name
            FROM required_triggers required
            WHERE NOT EXISTS (
                SELECT 1 FROM pg_trigger actual
                WHERE actual.tgrelid = to_regclass('public.' || required.table_name)
                  AND actual.tgname = required.trigger_name
                  AND actual.tgenabled <> 'D'
            )
            UNION ALL
            SELECT 'foreign-key:' || required.table_name || '.' || required.column_name
            FROM history_references required
            WHERE NOT EXISTS (
                SELECT 1
                FROM pg_constraint reference
                JOIN pg_attribute referencing ON referencing.attrelid = reference.conrelid
                 AND referencing.attnum = reference.conkey[1]
                WHERE reference.conrelid = to_regclass('public.' || required.table_name)
                  AND reference.confrelid = to_regclass('public.users')
                  AND referencing.attname = required.column_name
                  AND NOT referencing.attnotnull
                  AND reference.confdeltype = 'n'
            )
            ORDER BY 1
            """;

    private final JdbcTemplate jdbcTemplate;

    public AiChatSchemaHealthIndicator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Health health() {
        try {
            List<String> missingObjects = jdbcTemplate.queryForList(MISSING_OBJECTS_SQL, String.class);
            if (missingObjects.isEmpty()) {
                return Health.up()
                        .withDetail("schema", "ai-chat-v26")
                        .build();
            }
            return Health.down()
                    .withDetail("schema", "ai-chat-v26")
                    .withDetail("reason", "required-schema-objects-missing")
                    .withDetail("missingObjects", missingObjects)
                    .build();
        } catch (DataAccessException exception) {
            log.error("AI Chat schema readiness query failed", exception);
            return Health.down()
                    .withDetail("schema", "ai-chat-v26")
                    .withDetail("reason", "schema-readiness-query-failed")
                    .build();
        }
    }
}
