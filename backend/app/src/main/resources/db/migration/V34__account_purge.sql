-- Durable account purge: the task that restricts an account, the ledger of work that may still copy or
-- write its data, the registry of stored objects, and the fence that stops every writer (including
-- replicas of the previous release) from adding data for an account being removed.

CREATE TABLE IF NOT EXISTS account_purge (
    user_id VARCHAR(36) PRIMARY KEY,
    origin VARCHAR(10) NOT NULL,
    state VARCHAR(20) NOT NULL,
    requested_at TIMESTAMP NOT NULL,
    completed_at TIMESTAMP,
    pending_reason VARCHAR(64),
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP,
    claim_id VARCHAR(36),
    claimed_until TIMESTAMP,
    progress_token_hash VARCHAR(64),
    progress_expires_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_account_purge_due ON account_purge (next_attempt_at) WHERE state <> 'PURGED';
CREATE UNIQUE INDEX IF NOT EXISTS uk_account_purge_token ON account_purge (progress_token_hash);

-- A row exists while somebody may still send or write data of the user; only its owner or an operator
-- holding evidence removes it.
CREATE TABLE IF NOT EXISTS account_work (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    kind VARCHAR(10) NOT NULL,
    state VARCHAR(10) NOT NULL,
    started_at TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_account_work_user ON account_work (user_id);

CREATE TABLE IF NOT EXISTS stored_file (
    object_key VARCHAR(512) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL,
    state VARCHAR(10) NOT NULL,
    updated_at TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_stored_file_user ON stored_file (user_id);
CREATE INDEX IF NOT EXISTS idx_stored_file_state ON stored_file (state);

ALTER TABLE outbox_message ADD COLUMN IF NOT EXISTS owner_user_id VARCHAR(36);
ALTER TABLE outbox_message ADD COLUMN IF NOT EXISTS claim_id VARCHAR(36);
CREATE INDEX IF NOT EXISTS idx_outbox_owner ON outbox_message (owner_user_id);

-- Attribution comes only from trusted data: the typed userId of a command, or the current owner of the
-- resume or job a parse command names. Anything else stays unknown.
CREATE OR REPLACE FUNCTION outbox_owner(payload TEXT) RETURNS VARCHAR AS $$
DECLARE
    command JSONB;
BEGIN
    BEGIN
        command := payload::jsonb;
    -- jsonb cannot hold every text a command may carry, such as an escaped NUL.
    EXCEPTION WHEN invalid_text_representation OR untranslatable_character THEN
        RETURN NULL;
    END;
    -- Owners that disagree are not guessed between.
    RETURN (SELECT CASE WHEN count(DISTINCT named.owner) = 1 THEN min(named.owner) END
              FROM (VALUES
                  (command ->> 'userId'),
                  ((SELECT g.user_id::text FROM resume_versions v
                      JOIN resume_groups g ON g.id::text = v.group_id::text
                     WHERE v.id::text = command ->> 'resumeId')),
                  ((SELECT j.user_id::text FROM jobs j WHERE j.id::text = command ->> 'jobId'))
              ) AS named(owner));
END
$$ LANGUAGE plpgsql STABLE;

-- The key share lock conflicts with the FOR UPDATE an accepted purge takes on the account, so a write
-- either commits before the purge is accepted or sees it.
CREATE OR REPLACE FUNCTION assert_account_writable(owner TEXT) RETURNS VOID AS $$
BEGIN
    IF owner IS NULL OR owner !~ '^[0-9a-fA-F-]{36}$' THEN
        RETURN;
    END IF;
    PERFORM 1 FROM users WHERE id = owner::uuid FOR KEY SHARE;
    IF EXISTS (SELECT 1 FROM account_purge WHERE user_id = owner) THEN
        RAISE EXCEPTION 'account_purge_restricted' USING ERRCODE = 'check_violation';
    END IF;
END
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION reject_purged_owner() RETURNS TRIGGER AS $$
DECLARE
    owner TEXT;
BEGIN
    EXECUTE TG_ARGV[0] INTO owner USING NEW;
    PERFORM assert_account_writable(owner);
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION attribute_outbox_message() RETURNS TRIGGER AS $$
BEGIN
    NEW.owner_user_id := coalesce(NEW.owner_user_id, outbox_owner(NEW.payload));
    PERFORM assert_account_writable(NEW.owner_user_id);
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

-- An accepted purge keeps the account deleted: no restore or status change, from any release.
CREATE OR REPLACE FUNCTION keep_purged_account_deleted() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.status <> 'DELETED' AND EXISTS (SELECT 1 FROM account_purge WHERE user_id = NEW.id::text) THEN
        RAISE EXCEPTION 'account_purge_restricted' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_outbox_attribute ON outbox_message;
CREATE TRIGGER trg_outbox_attribute BEFORE INSERT ON outbox_message
    FOR EACH ROW EXECUTE FUNCTION attribute_outbox_message();
DROP TRIGGER IF EXISTS trg_users_purge_fence ON users;
CREATE TRIGGER trg_users_purge_fence BEFORE UPDATE ON users
    FOR EACH ROW EXECUTE FUNCTION keep_purged_account_deleted();

DO
$$
    DECLARE
        fence RECORD;
    BEGIN
        FOR fence IN
            SELECT * FROM (VALUES
                ('user_profiles', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('user_credentials', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('user_oauth_bindings', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('resume_groups', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('resume_versions', 'INSERT OR UPDATE',
                 'SELECT user_id::text FROM resume_groups WHERE id::text = ($1).group_id::text'),
                ('jobs', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('job_scores', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('job_match_results', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('conversations', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                ('messages', 'INSERT OR UPDATE',
                 'SELECT user_id::text FROM conversations WHERE id::text = ($1).conversation_id::text'),
                ('application_trackings', 'INSERT OR UPDATE', 'SELECT ($1).user_id::text'),
                -- Updates of these two only close or clean up what already exists.
                ('account_work', 'INSERT', 'SELECT ($1).user_id::text'),
                ('stored_file', 'INSERT', 'SELECT ($1).user_id::text')
            ) AS fences(table_name, events, owner_query)
        LOOP
            EXECUTE format('DROP TRIGGER IF EXISTS trg_%s_purge_fence ON %I', fence.table_name, fence.table_name);
            EXECUTE format('CREATE TRIGGER trg_%s_purge_fence BEFORE %s ON %I FOR EACH ROW '
                               'EXECUTE FUNCTION reject_purged_owner(%L)',
                           fence.table_name, fence.events, fence.table_name, fence.owner_query);
        END LOOP;
    END
$$;

-- A derived copy written after its source was removed would survive the purge, so it needs the source.
CREATE OR REPLACE FUNCTION require_source_owner() RETURNS TRIGGER AS $$
DECLARE
    owner TEXT;
BEGIN
    EXECUTE TG_ARGV[0] INTO owner USING NEW;
    IF owner IS NULL THEN
        RAISE EXCEPTION 'account_purge_restricted' USING ERRCODE = 'check_violation';
    END IF;
    PERFORM assert_account_writable(owner);
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_resume_vectors_purge_fence ON resume_vectors;
CREATE TRIGGER trg_resume_vectors_purge_fence BEFORE INSERT OR UPDATE ON resume_vectors
    FOR EACH ROW EXECUTE FUNCTION require_source_owner(
        'SELECT g.user_id::text FROM resume_versions v JOIN resume_groups g ON g.id::text = v.group_id::text '
        'WHERE v.id::text = ($1).resume_version_id::text');
DROP TRIGGER IF EXISTS trg_job_vectors_purge_fence ON job_vectors;
CREATE TRIGGER trg_job_vectors_purge_fence BEFORE INSERT OR UPDATE ON job_vectors
    FOR EACH ROW EXECUTE FUNCTION require_source_owner(
        'SELECT user_id::text FROM jobs WHERE id::text = ($1).job_id::text');
DROP TRIGGER IF EXISTS trg_job_dataset_purge_fence ON job_dataset;
CREATE TRIGGER trg_job_dataset_purge_fence BEFORE INSERT OR UPDATE ON job_dataset
    FOR EACH ROW WHEN (NEW.source = 'USER_SUBMITTED') EXECUTE FUNCTION require_source_owner(
        'SELECT user_id::text FROM jobs WHERE id::text = ($1).external_id');

-- Ids of entities a user has since deleted: queued copies and storage prefixes may still name them.
CREATE TABLE IF NOT EXISTS retired_entity (
    entity_id VARCHAR(64) PRIMARY KEY,
    user_id   VARCHAR(36) NOT NULL,
    kind      VARCHAR(32) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_retired_entity_user ON retired_entity (user_id);

CREATE OR REPLACE FUNCTION remember_deleted_entity() RETURNS TRIGGER AS $$
DECLARE
    owner TEXT;
BEGIN
    EXECUTE TG_ARGV[0] INTO owner USING OLD;
    IF owner IS NOT NULL THEN
        INSERT INTO retired_entity (entity_id, user_id, kind) VALUES (OLD.id::text, owner, TG_TABLE_NAME)
        ON CONFLICT DO NOTHING;
    END IF;
    RETURN OLD;
END
$$ LANGUAGE plpgsql;

-- Versions removed by the cascade of their group can no longer name their owner themselves.
CREATE OR REPLACE FUNCTION remember_deleted_group_versions() RETURNS TRIGGER AS $$
BEGIN
    INSERT INTO retired_entity (entity_id, user_id, kind)
    SELECT v.id::text, OLD.user_id::text, 'resume_versions' FROM resume_versions v
     WHERE v.group_id::text = OLD.id::text
    ON CONFLICT DO NOTHING;
    RETURN OLD;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_resume_groups_retired ON resume_groups;
CREATE TRIGGER trg_resume_groups_retired BEFORE DELETE ON resume_groups
    FOR EACH ROW EXECUTE FUNCTION remember_deleted_group_versions();
DROP TRIGGER IF EXISTS trg_resume_versions_retired ON resume_versions;
CREATE TRIGGER trg_resume_versions_retired BEFORE DELETE ON resume_versions
    FOR EACH ROW EXECUTE FUNCTION remember_deleted_entity(
        'SELECT user_id::text FROM resume_groups WHERE id::text = ($1).group_id::text');
DROP TRIGGER IF EXISTS trg_jobs_retired ON jobs;
CREATE TRIGGER trg_jobs_retired BEFORE DELETE ON jobs
    FOR EACH ROW EXECUTE FUNCTION remember_deleted_entity('SELECT ($1).user_id::text');
DROP TRIGGER IF EXISTS trg_job_match_results_retired ON job_match_results;
CREATE TRIGGER trg_job_match_results_retired BEFORE DELETE ON job_match_results
    FOR EACH ROW EXECUTE FUNCTION remember_deleted_entity('SELECT ($1).user_id::text');
DROP TRIGGER IF EXISTS trg_conversations_retired ON conversations;
CREATE TRIGGER trg_conversations_retired BEFORE DELETE ON conversations
    FOR EACH ROW EXECUTE FUNCTION remember_deleted_entity('SELECT ($1).user_id::text');

-- Existing resume objects keep the exact key stored with them.
INSERT INTO stored_file (object_key, user_id, state, updated_at)
SELECT DISTINCT ON (v.storage_path) v.storage_path, g.user_id::text, 'STORED', now()
  FROM resume_versions v JOIN resume_groups g ON g.id::text = v.group_id::text
 WHERE v.storage_path IS NOT NULL AND length(v.storage_path) <= 512
ON CONFLICT (object_key) DO NOTHING;

UPDATE outbox_message SET owner_user_id = outbox_owner(payload) WHERE owner_user_id IS NULL;

-- Nothing proves that whoever claimed these rows has stopped sending them.
INSERT INTO account_work (id, user_id, kind, state, started_at)
SELECT gen_random_uuid()::text, owner_user_id, 'SEND', 'UNCERTAIN', now()
  FROM outbox_message
 WHERE owner_user_id IS NOT NULL
   AND (status = 'PROCESSING' OR (status <> 'SENT' AND last_error_code IN ('STALE_CLAIM', 'PUBLISH_TIMEOUT')));

-- A command without a traceable owner names an entity that no longer exists: it can never be sent, and
-- its payload is dropped rather than guessed to belong to somebody.
UPDATE outbox_message SET status = 'DEAD', last_error_code = 'UNATTRIBUTED', payload = '{}',
                          next_attempt_at = NULL, locked_at = NULL, worker_id = NULL
 WHERE owner_user_id IS NULL AND status <> 'SENT';
UPDATE outbox_message SET payload = '{}' WHERE owner_user_id IS NULL;

UPDATE outbox_message SET status = 'FAILED', last_error_code = 'STALE_CLAIM', next_attempt_at = now(),
                          locked_at = NULL, worker_id = NULL
 WHERE status = 'PROCESSING';

-- A sender of the previous release cannot set claim_id, so it can no longer claim a message.
ALTER TABLE outbox_message DROP CONSTRAINT IF EXISTS chk_outbox_claim;
ALTER TABLE outbox_message ADD CONSTRAINT chk_outbox_claim CHECK ((status = 'PROCESSING') = (claim_id IS NOT NULL));
