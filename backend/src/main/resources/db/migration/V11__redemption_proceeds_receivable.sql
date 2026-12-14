-- Tracks mutual fund redemption proceeds receivable between an AMC/RTA redemption confirmation
-- ("All Free Units" or unit-specified request) and the settlement bank credit.
-- Existing rows default to SETTLED so historical redemptions are never treated as receivables.
-- Idempotent so a database Hibernate `ddl-auto: update` already patched finds everything in place.

ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS proceeds_status character varying(20) NOT NULL DEFAULT 'SETTLED';
ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS request_event_id bigint;
ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS estimated_proceeds numeric(18, 2);
ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_date date;
ALTER TABLE mf_redemptions ADD COLUMN IF NOT EXISTS settlement_event_id bigint;

CREATE INDEX IF NOT EXISTS idx_mf_redemptions_user_proceeds
    ON mf_redemptions (user_id, proceeds_status);

CREATE INDEX IF NOT EXISTS idx_mf_redemptions_request_event
    ON mf_redemptions (request_event_id);
