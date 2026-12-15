-- ============================================================================
-- Resume Assistant - Complete Database Initialization Script
-- 智能求职助手 - 完整数据库初始化脚本
-- ============================================================================
-- This script merges all Flyway migrations (V1-V15) into a single init file
-- for development environments where Flyway is disabled.
-- 本脚本将所有 Flyway 迁移（V1-V15）合并为单个初始化文件，用于禁用 Flyway 的开发环境。
--
-- ⚠️ IMPORTANT: The vector dimension "vector(默认维度)" below is dynamically
--    substituted by init-db.sh using LLM_EMBEDDING_MODEL_DIMENSION (default 1536).
--    DO NOT reformat it into multiple lines or change the default value.
-- ⚠️ 重要提示：下面的向量维度 "vector(默认维度)" 将由 init-db.sh 根据环境变量
--    LLM_EMBEDDING_MODEL_DIMENSION 动态替换。请勿将其格式化为多行，
--    也不要更改默认值。
-- ============================================================================

-- ==========================================
-- V1: Authentication Module / 认证模块
-- ==========================================

-- 用户主体表 / User principal table
CREATE TABLE IF NOT EXISTS users
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    email VARCHAR
(
    255
) UNIQUE NOT NULL,
    email_verified BOOLEAN DEFAULT FALSE,
    role VARCHAR
(
    50
) DEFAULT 'JOB_SEEKER',
    status VARCHAR
(
    50
) DEFAULT 'ACTIVE',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

-- 用户资料表 / User profile table
CREATE TABLE IF NOT EXISTS user_profiles
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    user_id UUID REFERENCES users
(
    id
) ON DELETE CASCADE,
    full_name VARCHAR
(
    255
),
    avatar_url VARCHAR
(
    1000
),
    phone VARCHAR
(
    50
),
    target_position VARCHAR
(
    255
),
    preferred_location VARCHAR
(
    255
),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE
(
    user_id
)
    );

-- 本地认证凭证表 / Local authentication credentials table
CREATE TABLE IF NOT EXISTS user_credentials
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    user_id UUID REFERENCES users
(
    id
) ON DELETE CASCADE,
    credential_type VARCHAR
(
    50
) NOT NULL,
    credential_value VARCHAR
(
    255
) NOT NULL,
    last_changed_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE
(
    user_id,
    credential_type
)
    );

-- OAuth绑定表 / OAuth binding table
CREATE TABLE IF NOT EXISTS user_oauth_bindings
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    user_id UUID REFERENCES users
(
    id
) ON DELETE CASCADE,
    provider VARCHAR
(
    50
) NOT NULL,
    provider_user_id VARCHAR
(
    255
) NOT NULL,
    email VARCHAR
(
    255
),
    display_name VARCHAR
(
    255
),
    avatar_url VARCHAR
(
    1000
),
    access_token TEXT,
    refresh_token TEXT,
    expires_at TIMESTAMP,
    is_primary BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE
(
    provider,
    provider_user_id
)
    );

-- 索引 / Indexes
CREATE INDEX IF NOT EXISTS idx_users_email ON users (email);
CREATE INDEX IF NOT EXISTS idx_oauth_bindings_user ON user_oauth_bindings (user_id);
CREATE INDEX IF NOT EXISTS idx_oauth_bindings_email ON user_oauth_bindings (email);
CREATE INDEX IF NOT EXISTS idx_credentials_user ON user_credentials (user_id);

-- ==========================================
-- V2: Resume Module / 简历模块
-- ==========================================

-- 创建简历组表（一份简历的整体概念）/ Create resume group table
CREATE TABLE IF NOT EXISTS resume_groups
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    user_id UUID NOT NULL,
    title VARCHAR
(
    255
) NOT NULL,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                             CONSTRAINT fk_resume_group_user FOREIGN KEY (user_id)
    REFERENCES users
(
    id
)
                         ON DELETE CASCADE
    );

CREATE INDEX IF NOT EXISTS idx_resume_groups_user_id ON resume_groups (user_id);

COMMENT
ON TABLE resume_groups IS '简历组表 - 代表一份简历的整体概念 / Resume group table representing the overall concept of a resume';

-- 创建简历版本表（原版/转换版/AI版）/ Create resume version table
CREATE TABLE IF NOT EXISTS resume_versions
(
    id
    UUID
    PRIMARY
    KEY
    DEFAULT
    gen_random_uuid
(
),
    group_id UUID NOT NULL,
    version_type VARCHAR
(
    20
) NOT NULL DEFAULT 'ORIGINAL',
    original_file_name VARCHAR
(
    255
),
    stored_file_name VARCHAR
(
    255
),
    file_type VARCHAR
(
    100
),
    file_size BIGINT,
    storage_path TEXT,
    storage_provider VARCHAR
(
    50
) DEFAULT 'minio',
    content TEXT,
    parsed_content JSONB,
    ai_optimization_id UUID,
    status VARCHAR
(
    20
) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                             CONSTRAINT fk_version_group FOREIGN KEY (group_id)
    REFERENCES resume_groups
(
    id
)
                         ON DELETE CASCADE,
    CONSTRAINT chk_version_type CHECK
(
    version_type
    IN
(
    'ORIGINAL',
    'CONVERTED',
    'AI_OPTIMIZED'
)),
    CONSTRAINT chk_version_status CHECK
(
    status
    IN
(
    'ACTIVE',
    'ARCHIVED'
))
    );

-- 唯一约束：每个简历组每种类型只能有一个ACTIVE版本
CREATE UNIQUE INDEX IF NOT EXISTS idx_unique_active_version
    ON resume_versions (group_id, version_type)
    WHERE status = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_resume_versions_group_id ON resume_versions (group_id);
CREATE INDEX IF NOT EXISTS idx_resume_versions_group_type ON resume_versions (group_id, version_type);

COMMENT
ON TABLE resume_versions IS '简历版本表 - 存储原版、转换版、AI版 / Resume version table storing original, converted, and AI-optimized versions';
COMMENT
ON COLUMN resume_versions.version_type IS '版本类型: ORIGINAL(原版), CONVERTED(转换版), AI_OPTIMIZED(AI版) / Version type: ORIGINAL, CONVERTED, AI_OPTIMIZED';
COMMENT
ON COLUMN resume_versions.content IS 'Markdown内容，用于编辑转换版/AI版 / Markdown content for editing converted/AI versions';

-- 触发器函数 / Trigger function
CREATE
OR REPLACE FUNCTION update_updated_at_column()
    RETURNS TRIGGER AS
$$
BEGIN
    NEW.updated_at
= CURRENT_TIMESTAMP;
RETURN NEW;
END;
$$
language 'plpgsql';

-- 触发器 / Triggers
DROP TRIGGER IF EXISTS update_resume_groups_updated_at ON resume_groups;
CREATE TRIGGER update_resume_groups_updated_at
    BEFORE UPDATE
    ON resume_groups
    FOR EACH ROW
    EXECUTE FUNCTION update_updated_at_column();

DROP TRIGGER IF EXISTS update_resume_versions_updated_at ON resume_versions;
CREATE TRIGGER update_resume_versions_updated_at
    BEFORE UPDATE
    ON resume_versions
    FOR EACH ROW
    EXECUTE FUNCTION update_updated_at_column();

-- ==========================================
-- V3: Job Module / 职位模块
-- ==========================================

CREATE TABLE IF NOT EXISTS jobs
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    user_id VARCHAR
(
    64
) NOT NULL,
    original_url TEXT NOT NULL,
    image_check_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR
(
    32
) NOT NULL,
    parsed_content JSONB,
    error_message TEXT,
    hidden_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_jobs_user_id ON jobs (user_id);
CREATE INDEX IF NOT EXISTS idx_jobs_status ON jobs (status);
CREATE INDEX IF NOT EXISTS idx_jobs_user_hidden_at ON jobs (user_id, hidden_at);

-- 职位评分记录表 / Job score records
CREATE TABLE IF NOT EXISTS job_scores
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    job_id VARCHAR
(
    64
) NOT NULL,
    resume_version_id VARCHAR
(
    64
) NOT NULL,
    user_id VARCHAR
(
    64
) NOT NULL,
    suitable BOOLEAN,
    final_score FLOAT,
    skill_score FLOAT,
    experience_score FLOAT,
    overall_score FLOAT,
    summary TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_job_scores_job_id ON job_scores (job_id);
CREATE INDEX IF NOT EXISTS idx_job_scores_user_id ON job_scores (user_id);

-- ==========================================
-- V4: Conversation Module / 对话模块
-- ==========================================

CREATE TABLE IF NOT EXISTS conversations
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    user_id VARCHAR
(
    64
) NOT NULL,
    title VARCHAR
(
    200
),
    status VARCHAR
(
    32
),
    resume_version_id VARCHAR
(
    64
),
    ai_optimized_version_id VARCHAR(64),  -- AI 工作副本版本 ID / AI working copy version ID
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_conversations_user_id ON conversations (user_id);
CREATE INDEX IF NOT EXISTS idx_conversations_status ON conversations (status);

CREATE TABLE IF NOT EXISTS messages
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    conversation_id VARCHAR
(
    64
) NOT NULL,
    role VARCHAR
(
    32
) NOT NULL,
    content TEXT,
    sequence INT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

ALTER TABLE messages
    ADD COLUMN IF NOT EXISTS file_url VARCHAR (500);

CREATE INDEX IF NOT EXISTS idx_messages_conversation_id ON messages (conversation_id);

-- ==========================================
-- V5: Tracking Module / 求职跟踪模块
-- ==========================================

CREATE TABLE IF NOT EXISTS application_trackings
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    user_id VARCHAR
(
    64
) NOT NULL,
    job_id VARCHAR
(
    64
),
    company_name VARCHAR
(
    200
),
    job_title VARCHAR
(
    200
),
    status VARCHAR
(
    32
) NOT NULL,
    applied_at DATE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    notes TEXT,
    events JSONB
    );

CREATE INDEX IF NOT EXISTS idx_application_trackings_user_id ON application_trackings (user_id);
CREATE INDEX IF NOT EXISTS idx_application_trackings_job_id ON application_trackings (job_id);
CREATE INDEX IF NOT EXISTS idx_application_trackings_status ON application_trackings (status);

-- ==========================================
-- V6: pgvector Extension / 向量扩展
-- ==========================================

CREATE
EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS resume_vectors
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    resume_version_id VARCHAR
(
    64
) NOT NULL UNIQUE,
    embedding         vector(1536),
    status            VARCHAR(32) NOT NULL,
    error_message     TEXT,
    created_at        TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_resume_vectors_version_id ON resume_vectors (resume_version_id);
CREATE INDEX IF NOT EXISTS idx_resume_vectors_status ON resume_vectors (status);

CREATE TABLE IF NOT EXISTS job_vectors
(
    id                VARCHAR(64) PRIMARY KEY,
    job_id            VARCHAR(64) NOT NULL UNIQUE,
    embedding         vector(1536),
    status            VARCHAR(32) NOT NULL,
    error_message     TEXT,
    title             TEXT,
    description       TEXT,
    requirements      JSONB,
    raw_content       TEXT,
    source_file       VARCHAR(255),
    model_version     VARCHAR(50),
    created_at        TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_job_vectors_job_id ON job_vectors (job_id);
CREATE INDEX IF NOT EXISTS idx_job_vectors_status ON job_vectors (status);

-- 全文搜索 GIN 索引 / Full-text search GIN index
CREATE INDEX IF NOT EXISTS idx_job_vectors_fts ON job_vectors
    USING GIN (to_tsvector('english', COALESCE(raw_content, '')));

-- ==========================================
-- V7: Drop unused table / 删除废弃表
-- ==========================================

DROP TABLE IF EXISTS resumes;

COMMENT
ON TABLE resume_groups IS '简历组表 - 代表一份简历的整体概念（取代旧版 resumes 表）/ Resume group table representing the overall concept of a resume (replaces old resumes table)';
COMMENT
ON TABLE resume_versions IS '简历版本表 - 存储原版、转换版、AI版 / Resume version table storing original, converted, and AI-optimized versions';

-- ==========================================
-- V8: Add resume parse status / 添加解析状态
-- ==========================================

ALTER TABLE resume_versions
    ADD COLUMN IF NOT EXISTS parse_status VARCHAR (20) NOT NULL DEFAULT 'PENDING';

ALTER TABLE resume_versions
    ADD COLUMN IF NOT EXISTS parse_error_message TEXT;

CREATE INDEX IF NOT EXISTS idx_resume_versions_parse_status ON resume_versions (parse_status);

-- ==========================================
-- V9: Job Matching / 职位匹配
-- ==========================================

CREATE TABLE IF NOT EXISTS job_matching_models
(
    id
    BIGSERIAL
    PRIMARY
    KEY,
    model_name
    VARCHAR
(
    100
) NOT NULL,
    model_version VARCHAR
(
    20
) NOT NULL,
    model_type VARCHAR
(
    50
) NOT NULL,
    storage_path VARCHAR
(
    500
) NOT NULL,
    evaluation_metrics JSONB,
    is_active BOOLEAN DEFAULT FALSE,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_job_matching_models_name_version ON job_matching_models (model_name, model_version);
CREATE INDEX IF NOT EXISTS idx_job_matching_models_is_active ON job_matching_models (is_active);

CREATE TABLE IF NOT EXISTS model_training_logs
(
    id
    BIGSERIAL
    PRIMARY
    KEY,
    model_name
    VARCHAR
(
    100
),
    model_version VARCHAR
(
    20
),
    model_type VARCHAR
(
    50
),
    status VARCHAR
(
    32
),
    metrics JSONB,
    log_message TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_model_training_logs_name_version ON model_training_logs (model_name, model_version);

CREATE TABLE IF NOT EXISTS job_dataset
(
    id
    BIGSERIAL
    PRIMARY
    KEY,
    external_id
    VARCHAR
(
    100
),
    title TEXT,
    company VARCHAR
(
    200
),
    description TEXT,
    requirements TEXT[],
    location VARCHAR
(
    200
),
    experience_level VARCHAR
(
    50
),
    source VARCHAR
(
    50
),
    raw_data JSONB,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_job_dataset_external_id ON job_dataset (external_id);
CREATE INDEX IF NOT EXISTS idx_job_dataset_company ON job_dataset (company);

-- ==========================================
-- V10: Job Match Results / 职位匹配结果
-- ==========================================

CREATE TABLE IF NOT EXISTS job_match_results
(
    id
    VARCHAR
(
    64
) PRIMARY KEY,
    user_id VARCHAR
(
    64
) NOT NULL,
    resume_version_id VARCHAR
(
    64
),
    query TEXT,
    status VARCHAR
(
    32
) NOT NULL,
    recall_results JSONB,
    ranked_results JSONB,
    recall_time_ms BIGINT,
    rank_time_ms BIGINT,
    model_version VARCHAR
(
    50
),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP
    );

CREATE INDEX IF NOT EXISTS idx_job_match_results_user_id ON job_match_results (user_id);
CREATE INDEX IF NOT EXISTS idx_job_match_results_status ON job_match_results (status);

-- ==========================================
-- V11: Add auth_provider / 添加认证源字段
-- ==========================================

ALTER TABLE users
    ADD COLUMN IF NOT EXISTS auth_provider VARCHAR (50) NOT NULL DEFAULT 'EMAIL';

CREATE INDEX IF NOT EXISTS idx_users_auth_provider ON users (auth_provider);

-- ==========================================
-- V12: Add job_id to conversations / 对话表添加职位ID
-- ==========================================

ALTER TABLE conversations
    ADD COLUMN IF NOT EXISTS job_id VARCHAR (64);

CREATE INDEX IF NOT EXISTS idx_conversations_job_id ON conversations(job_id);
CREATE INDEX IF NOT EXISTS idx_conversations_ai_optimized_version_id ON conversations(ai_optimized_version_id);

-- ==========================================
-- V12: Dynamic configuration / 动态配置
-- ==========================================
-- Development uses this bootstrap file instead of Flyway. Keep this block in
-- sync with V26__dynamic_config.sql so clean volumes include management-plane
-- configuration required by AI Chat context settings.
CREATE TABLE IF NOT EXISTS dynamic_config (
    config_key VARCHAR(100) PRIMARY KEY,
    config_value JSONB NOT NULL,
    default_value JSONB NOT NULL,
    description VARCHAR(500),
    category VARCHAR(50) NOT NULL,
    value_type VARCHAR(20) NOT NULL DEFAULT 'STRING',
    is_sensitive BOOLEAN DEFAULT FALSE,
    is_readonly BOOLEAN DEFAULT FALSE,
    updated_by UUID REFERENCES users(id) ON DELETE SET NULL,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT NOW(),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT NOW()
);

INSERT INTO dynamic_config (config_key, config_value, default_value, description, category, value_type) VALUES
('captcha.enabled', 'true', 'true', 'Enable slider CAPTCHA', 'security', 'BOOLEAN'),
('captcha.tolerance', '8', '8', 'CAPTCHA drag tolerance (pixels)', 'security', 'NUMBER'),
('captcha.maxAttempts', '5', '5', 'Max CAPTCHA attempts per IP', 'security', 'NUMBER'),
('captcha.tokenExpiry', '300', '300', 'CAPTCHA token lifetime (seconds)', 'security', 'NUMBER'),
('emailVerification.enabled', 'false', 'false', 'Require email verification on register', 'email', 'BOOLEAN'),
('emailVerification.codeExpiry', '300', '300', 'Verification code lifetime (seconds)', 'email', 'NUMBER'),
('llm.textModel', '"gemini/gemini-2.5-flash"', '"gemini/gemini-2.5-flash"', 'Text generation model', 'ai', 'STRING'),
('llm.visionModel', '"gemini/gemini-2.5-flash"', '"gemini/gemini-2.5-flash"', 'Vision model for PDF/image', 'ai', 'STRING'),
('llm.embeddingModel', '"gemini/gemini-embedding-001"', '"gemini/gemini-embedding-001"', 'Embedding model', 'ai', 'STRING'),
('feature.googleAuth', 'true', 'true', 'Google OAuth login', 'feature', 'BOOLEAN'),
('feature.chat', 'true', 'true', 'AI chat assistant', 'feature', 'BOOLEAN'),
('feature.jobMatching', 'true', 'true', 'Job matching with AI', 'feature', 'BOOLEAN'),
('rateLimit.api', '100', '100', 'API rate limit (req/min)', 'rate', 'NUMBER'),
('rateLimit.auth', '10', '10', 'Auth rate limit (req/min)', 'rate', 'NUMBER'),
('log.backendLevel', '"INFO"', '"INFO"', 'Backend log level', 'logging', 'STRING'),
('log.aiServiceLevel', '"INFO"', '"INFO"', 'AI service log level', 'logging', 'STRING')
ON CONFLICT DO NOTHING;

-- ==========================================
-- V13: Outbox Message / 事务发件箱消息表
-- ==========================================

-- Outbox 消息表 / Outbox message table
-- 用于事务发件箱模式，保证数据库写入与 MQ 消息发布的原子性
-- Used for the Transactional Outbox pattern to ensure atomicity between DB writes and MQ publishing
CREATE TABLE IF NOT EXISTS outbox_message
(
    id
    VARCHAR
(
    36
) PRIMARY KEY DEFAULT gen_random_uuid
(
),
    exchange VARCHAR
(
    255
) NOT NULL,
    routing_key VARCHAR
(
    255
) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR
(
    20
) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at TIMESTAMP
    );

-- 索引：按状态查询 PENDING 记录（OutboxRelayScheduler 轮询用）
-- Index for querying PENDING records (used by OutboxRelayScheduler polling)
CREATE INDEX IF NOT EXISTS idx_outbox_status ON outbox_message(status);

-- 索引：按状态 + 发送时间查询过期记录（OutboxCleanupScheduler 清理用）
-- Index for querying expired records by status + sent time (used by OutboxCleanupScheduler)
CREATE INDEX IF NOT EXISTS idx_outbox_status_sent_at ON outbox_message(status, sent_at);

-- ==========================================
-- V18-V24: Optimistic locking columns / 乐观锁字段
-- ==========================================
-- Keep the dev bootstrap schema aligned with Flyway migrations.
-- 保持开发环境初始化脚本与 Flyway 迁移一致。

ALTER TABLE jobs ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN jobs.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE resume_groups ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN resume_groups.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE conversations ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN conversations.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE job_match_results ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN job_match_results.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE application_trackings ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN application_trackings.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE users ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN users.version IS 'Optimistic locking version / 乐观锁版本号';

ALTER TABLE job_matching_models ADD COLUMN IF NOT EXISTS optimistic_version BIGINT NOT NULL DEFAULT 0;

-- ==========================================
-- V25: Chat context compaction / 对话上下文压缩
-- ==========================================
-- Keep the clean dev bootstrap aligned with V27__chat_context_compaction.sql.
INSERT INTO dynamic_config (config_key, config_value, default_value, description, category, value_type) VALUES
('chat.contextWindow', '1000000', '1000000', 'Context window size in tokens for usage indicator denominator', 'ai', 'NUMBER'),
('chat.compactThreshold', '80', '80', 'Usage ratio (%) above which compact advisory is shown', 'ai', 'NUMBER')
ON CONFLICT DO NOTHING;

ALTER TABLE conversations ADD COLUMN IF NOT EXISTS context_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS total_tokens_used BIGINT NOT NULL DEFAULT 0;
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS context_summary TEXT;
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS compacted_through_sequence INTEGER NOT NULL DEFAULT 0;

COMMENT ON COLUMN conversations.context_tokens IS 'Prompt tokens from the most recent AI call / 最近一次 AI 调用的 prompt tokens';
COMMENT ON COLUMN conversations.total_tokens_used IS 'Cumulative tokens consumed across all AI calls / 所有 AI 调用的累计 token 消耗';
COMMENT ON COLUMN conversations.context_summary IS 'LLM-generated summary of compacted message history / LLM 生成的压缩历史摘要';
COMMENT ON COLUMN conversations.compacted_through_sequence IS 'Last message sequence number covered by the summary / 摘要已覆盖到的最后一条消息序号';

-- ==========================================
-- V26: AI chat request state and outbox retry
-- ==========================================
ALTER TABLE conversations
    ADD COLUMN IF NOT EXISTS compaction_request_id VARCHAR(36),
    ADD COLUMN IF NOT EXISTS ai_reply_request_id VARCHAR(36),
    ADD COLUMN IF NOT EXISTS ai_reply_status VARCHAR(20) NOT NULL DEFAULT 'IDLE',
    ADD COLUMN IF NOT EXISTS ai_reply_error_code VARCHAR(64),
    ADD COLUMN IF NOT EXISTS ai_reply_started_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS ai_reply_completed_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS ai_reply_user_message_sequence INTEGER,
    ADD COLUMN IF NOT EXISTS ai_reply_assistant_message_sequence INTEGER;

CREATE INDEX IF NOT EXISTS idx_conversations_ai_reply_pending
    ON conversations (ai_reply_status, ai_reply_started_at);

ALTER TABLE outbox_message
    ADD COLUMN IF NOT EXISTS attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS last_error_code VARCHAR(64),
    ADD COLUMN IF NOT EXISTS locked_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS worker_id VARCHAR(128);

UPDATE outbox_message
SET next_attempt_at = COALESCE(next_attempt_at, created_at)
WHERE status IN ('PENDING', 'FAILED');

CREATE INDEX IF NOT EXISTS idx_outbox_due
    ON outbox_message (status, next_attempt_at, created_at);
CREATE INDEX IF NOT EXISTS idx_outbox_stale_processing
    ON outbox_message (status, locked_at);
COMMENT ON COLUMN job_matching_models.optimistic_version IS 'Optimistic locking version / 乐观锁版本号（与业务 model_version 区分）';

-- ==========================================
-- V11: Admin audit log
-- ==========================================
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

-- ==========================================
-- V27: Operational error events
-- ==========================================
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


-- ==========================================
-- V16 / V33: Lookup indexes shared with migrated databases
-- ==========================================
-- The HNSW index of V17 depends on the embedding dimension, so init-db.sh creates it.
CREATE INDEX IF NOT EXISTS idx_messages_sequence ON messages (conversation_id, sequence);
CREATE INDEX IF NOT EXISTS idx_job_scores_job_resume ON job_scores (job_id, resume_version_id);
CREATE INDEX IF NOT EXISTS idx_conversations_user_status ON conversations (user_id, status);
CREATE INDEX IF NOT EXISTS idx_resume_vectors_status_created ON resume_vectors (status, created_at);
CREATE INDEX IF NOT EXISTS idx_job_vectors_status_created ON job_vectors (status, created_at);

-- ==========================================
-- V34: Account purge / 账号清除
-- ==========================================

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
