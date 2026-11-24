BEGIN;
ALTER TABLE external_ticket_option
  ADD COLUMN IF NOT EXISTS numbered boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS capacity_limited boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS place_group_ref varchar(255);
ALTER TABLE external_ticket_checkout
  ADD COLUMN IF NOT EXISTS numbered boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS capacity_limited boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS place_group_ref varchar(255),
  ADD COLUMN IF NOT EXISTS purchase_data text,
  ADD COLUMN IF NOT EXISTS accepted_at timestamptz;
ALTER TABLE external_issued_ticket
  ADD COLUMN IF NOT EXISTS provider_status varchar(32) NOT NULL DEFAULT 'sold',
  ADD COLUMN IF NOT EXISTS seat_label text;
CREATE UNIQUE INDEX IF NOT EXISTS external_issued_ticket_refund_scope_idx
  ON external_issued_ticket(provider_code, environment, ticket_ref, order_id);
CREATE TABLE IF NOT EXISTS external_ticket_refund (
  id uuid PRIMARY KEY,
  order_id bigint NOT NULL REFERENCES external_ticket_checkout(order_id),
  provider_code varchar(48) NOT NULL,
  environment varchar(32) NOT NULL,
  ticket_ref varchar(255) NOT NULL,
  amount_minor integer NOT NULL CHECK (amount_minor > 0),
  note varchar(1000) NOT NULL,
  requested_by varchar(255) NOT NULL,
  requested_at timestamptz NOT NULL,
  state varchar(32) NOT NULL,
  payment_ref varchar(255),
  payment_attempted boolean NOT NULL DEFAULT false,
  processing boolean NOT NULL DEFAULT false,
  next_check_at timestamptz NOT NULL,
  UNIQUE(provider_code, environment, ticket_ref),
  FOREIGN KEY(provider_code, environment, ticket_ref, order_id)
    REFERENCES external_issued_ticket(provider_code, environment, ticket_ref, order_id)
);
CREATE INDEX IF NOT EXISTS external_ticket_refund_work_idx ON external_ticket_refund(state, next_check_at);
CREATE UNIQUE INDEX IF NOT EXISTS external_ticket_refund_payment_idx ON external_ticket_refund(payment_ref);
COMMIT;
