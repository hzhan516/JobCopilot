-- Forward repair for databases that were baselined at V32 without ever running V25 to V32
-- (an init.sql database predating the admin tables), and convergence of init.sql databases with
-- migrated ones. Every statement is a no-op on a database that really ran V1 to V32.

CREATE TABLE IF NOT EXISTS admin_audit_log (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    action VARCHAR(100) NOT NULL,
    target_type VARCHAR(50),
    target_id VARCHAR(255),
    details JSONB,
    ip_address VARCHAR(45),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_audit_log_admin ON admin_audit_log(admin_user_id);
CREATE INDEX IF NOT EXISTS idx_audit_log_created ON admin_audit_log(created_at DESC);
ALTER TABLE admin_audit_log ALTER COLUMN admin_user_id DROP NOT NULL;

DO
$$
    BEGIN
        IF NOT EXISTS (SELECT 1 FROM pg_constraint
                       WHERE conrelid = 'admin_audit_log'::regclass
                         AND conname = 'admin_audit_log_admin_user_id_fkey' AND confdeltype = 'n') THEN
            ALTER TABLE admin_audit_log DROP CONSTRAINT IF EXISTS admin_audit_log_admin_user_id_fkey;
            ALTER TABLE admin_audit_log ADD CONSTRAINT admin_audit_log_admin_user_id_fkey
                FOREIGN KEY (admin_user_id) REFERENCES users(id) ON DELETE SET NULL;
        END IF;
        IF NOT EXISTS (SELECT 1 FROM pg_constraint
                       WHERE conrelid = 'dynamic_config'::regclass
                         AND conname = 'dynamic_config_updated_by_fkey' AND confdeltype = 'n') THEN
            ALTER TABLE dynamic_config DROP CONSTRAINT IF EXISTS dynamic_config_updated_by_fkey;
            ALTER TABLE dynamic_config ADD CONSTRAINT dynamic_config_updated_by_fkey
                FOREIGN KEY (updated_by) REFERENCES users(id) ON DELETE SET NULL;
        END IF;
    END
$$;

CREATE TABLE IF NOT EXISTS operational_error_events (
    id UUID PRIMARY KEY,
    source VARCHAR(32) NOT NULL,
    error_code VARCHAR(64) NOT NULL,
    correlation_id VARCHAR(64) NOT NULL,
    attempt_id VARCHAR(64) NOT NULL,
    summary VARCHAR(200) NOT NULL,
    occurred_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_operational_error_attempt UNIQUE (source, attempt_id)
);
CREATE INDEX IF NOT EXISTS idx_operational_error_occurred ON operational_error_events (occurred_at DESC);

-- init.sql databases never ran V16 and, outside the Compose bootstrap, V17.
CREATE INDEX IF NOT EXISTS idx_messages_sequence ON messages (conversation_id, sequence);
CREATE INDEX IF NOT EXISTS idx_job_scores_job_resume ON job_scores (job_id, resume_version_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user_status ON conversations (user_id, status);
CREATE INDEX IF NOT EXISTS idx_resume_vectors_status_created ON resume_vectors (status, created_at);
CREATE INDEX IF NOT EXISTS idx_job_vectors_status_created ON job_vectors (status, created_at);

DO
$$
    BEGIN
        IF (SELECT atttypmod
            FROM pg_attribute
            WHERE attrelid = 'job_vectors'::regclass
              AND attname = 'embedding') <= 2000 THEN
            CREATE INDEX IF NOT EXISTS idx_job_vectors_embedding_hnsw
                ON job_vectors
                USING hnsw (embedding vector_cosine_ops)
                WITH (m = 16, ef_construction = 64);
        END IF;
    END
$$;
