-- Base table of the transactional outbox. It existed only in db/init.sql until now, so a
-- database built from migrations alone never had it and V29 failed on its ALTER TABLE.
-- IF NOT EXISTS keeps this a no-op for databases that were bootstrapped from init.sql.
CREATE TABLE IF NOT EXISTS outbox_message
(
    id          VARCHAR(36)  PRIMARY KEY DEFAULT gen_random_uuid(),
    exchange    VARCHAR(255) NOT NULL,
    routing_key VARCHAR(255) NOT NULL,
    payload     TEXT         NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    sent_at     TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_outbox_status ON outbox_message (status);
CREATE INDEX IF NOT EXISTS idx_outbox_status_sent_at ON outbox_message (status, sent_at);
