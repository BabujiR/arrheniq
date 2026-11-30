-- =============================================================================
-- V21: reminders in the app and by email (S3.6, URS-SCH-006)
--
-- app.notification (V7) gets a de-duplication key: the reminder job may run every hour, on several instances,
-- and must raise each reminder once per user (e.g. PULL_DUE:<time point>:<pull date>, so a pull date moved by
-- hand reminds again).
-- =============================================================================

ALTER TABLE app.notification ADD COLUMN dedupe_key text;

CREATE UNIQUE INDEX notification_dedupe_uq ON app.notification (tenant_id, user_id, dedupe_key)
    WHERE dedupe_key IS NOT NULL;
CREATE INDEX notification_inbox_idx ON app.notification (tenant_id, user_id, created_at DESC);
CREATE INDEX notification_unemailed_idx ON app.notification (tenant_id, user_id) WHERE emailed_at IS NULL;

COMMENT ON COLUMN app.notification.dedupe_key IS 'one reminder per user and key (URS-SCH-006); NULL for one-off notices';
