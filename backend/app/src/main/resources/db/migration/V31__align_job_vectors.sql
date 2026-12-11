-- The JPA entity and init.sql carry these job_vectors columns, but no migration ever added them,
-- so a database built from migrations alone failed Hibernate validation in production.
ALTER TABLE job_vectors
    ADD COLUMN IF NOT EXISTS title         TEXT,
    ADD COLUMN IF NOT EXISTS requirements  JSONB,
    ADD COLUMN IF NOT EXISTS raw_content   TEXT,
    ADD COLUMN IF NOT EXISTS source_file   VARCHAR(255),
    ADD COLUMN IF NOT EXISTS model_version VARCHAR(50);

ALTER TABLE job_vectors ALTER COLUMN description TYPE TEXT;

CREATE INDEX IF NOT EXISTS idx_job_vectors_fts ON job_vectors
    USING GIN (to_tsvector('english', COALESCE(raw_content, '')));
