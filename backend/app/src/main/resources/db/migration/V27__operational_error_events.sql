-- Committed job and AI reply failures shown to administrators.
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
