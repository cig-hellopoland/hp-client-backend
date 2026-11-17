BEGIN;
ALTER TABLE external_ticket_checkout
  ADD COLUMN IF NOT EXISTS delivery_token uuid,
  ADD COLUMN IF NOT EXISTS delivery_attempted_at timestamptz,
  ADD COLUMN IF NOT EXISTS delivery_sent_at timestamptz;
CREATE UNIQUE INDEX IF NOT EXISTS external_ticket_delivery_token_idx
  ON external_ticket_checkout(delivery_token);
COMMIT;
