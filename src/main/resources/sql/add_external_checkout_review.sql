BEGIN;
ALTER TABLE external_ticket_checkout
  ADD COLUMN IF NOT EXISTS review_reason varchar(64);
COMMIT;
