-- Deleting a user is permanent. Audit history and the last editor of a setting must survive it,
-- so these references are cleared instead of blocking the deletion.
ALTER TABLE admin_audit_log ALTER COLUMN admin_user_id DROP NOT NULL;
ALTER TABLE admin_audit_log DROP CONSTRAINT IF EXISTS admin_audit_log_admin_user_id_fkey;
ALTER TABLE admin_audit_log
    ADD CONSTRAINT admin_audit_log_admin_user_id_fkey
    FOREIGN KEY (admin_user_id) REFERENCES users(id) ON DELETE SET NULL;

ALTER TABLE dynamic_config DROP CONSTRAINT IF EXISTS dynamic_config_updated_by_fkey;
ALTER TABLE dynamic_config
    ADD CONSTRAINT dynamic_config_updated_by_fkey
    FOREIGN KEY (updated_by) REFERENCES users(id) ON DELETE SET NULL;
