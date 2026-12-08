BEGIN;
SET LOCAL search_path TO public;
SELECT pg_advisory_xact_lock(hashtext('hp_add_shared_purchase'));

CREATE TABLE IF NOT EXISTS shared_purchase (
  id uuid PRIMARY KEY,
  request_key uuid NOT NULL UNIQUE,
  fingerprint varchar(64) NOT NULL,
  user_id bigint,
  details_json text NOT NULL,
  state varchar(32) NOT NULL,
  total_minor integer NOT NULL CHECK (total_minor >= 0),
  payment_id varchar(255),
  payment_statement varchar(255),
  payment_url text,
  payment_deadline timestamptz,
  paid_at timestamptz,
  paid_minor integer,
  payment_accepted boolean NOT NULL DEFAULT false,
  review_reason varchar(255),
  created_at timestamptz NOT NULL,
  next_check_at timestamptz NOT NULL,
  processing boolean NOT NULL DEFAULT false
);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS purchase_id uuid REFERENCES shared_purchase(id);
CREATE INDEX IF NOT EXISTS orders_purchase_idx ON orders(purchase_id) WHERE purchase_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS shared_purchase_work_idx ON shared_purchase(state, next_check_at);

CREATE TABLE IF NOT EXISTS shared_purchase_part (
  order_id bigint PRIMARY KEY REFERENCES orders(id),
  purchase_id uuid NOT NULL REFERENCES shared_purchase(id),
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  total_minor integer NOT NULL CHECK (total_minor >= 0),
  state varchar(32) NOT NULL,
  expires_at timestamptz
);
CREATE INDEX IF NOT EXISTS shared_purchase_part_purchase_idx ON shared_purchase_part(purchase_id);
COMMIT;
