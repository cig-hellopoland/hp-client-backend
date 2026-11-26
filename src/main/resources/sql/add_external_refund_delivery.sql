BEGIN;
-- Run after add_biledo_extended_sales.sql, before starting the new backend.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns
    WHERE table_schema = current_schema() AND table_name = 'external_ticket_refund' AND column_name = 'mail_review') THEN
    ALTER TABLE external_ticket_refund ADD COLUMN mail_review boolean NOT NULL DEFAULT false;
    -- Do not send historical completion messages during the first migration.
    UPDATE external_ticket_refund SET mail_review = true WHERE state = 'REFUNDED';
  END IF;
END $$;
ALTER TABLE external_ticket_refund
  ADD COLUMN IF NOT EXISTS mail_attempt_id varchar(64),
  ADD COLUMN IF NOT EXISTS mail_attempted_at timestamptz,
  ADD COLUMN IF NOT EXISTS mail_sent_at timestamptz,
  ADD COLUMN IF NOT EXISTS mail_attempted_by varchar(255);
CREATE INDEX IF NOT EXISTS external_ticket_refund_mail_idx
  ON external_ticket_refund(id)
  WHERE state = 'REFUNDED' AND mail_attempted_at IS NULL AND mail_review = false;
COMMIT;
