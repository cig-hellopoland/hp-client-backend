BEGIN;

ALTER TABLE sightevent ALTER COLUMN hptid DROP NOT NULL;
ALTER TABLE orders ADD COLUMN IF NOT EXISTS ticket_provider_code varchar(48) REFERENCES ticket_provider(code);

CREATE TABLE IF NOT EXISTS external_ticket_option (
  id uuid PRIMARY KEY,
  offer_id bigint NOT NULL REFERENCES sightevent(id),
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  event_ref varchar(255) NOT NULL,
  venue_ref varchar(255),
  term_ref varchar(255) NOT NULL,
  place_ref varchar(255) NOT NULL,
  variant_ref varchar(255) NOT NULL,
  entry_at timestamptz NOT NULL,
  ticket_name varchar(255) NOT NULL,
  retail_price_minor integer NOT NULL CHECK (retail_price_minor > 0),
  enabled boolean NOT NULL DEFAULT false
);

CREATE INDEX IF NOT EXISTS external_ticket_option_offer_idx ON external_ticket_option(offer_id);

CREATE TABLE IF NOT EXISTS external_ticket_checkout (
  order_id bigint PRIMARY KEY REFERENCES orders(id),
  request_key uuid NOT NULL UNIQUE,
  option_id uuid NOT NULL,
  order_entry_id bigint NOT NULL UNIQUE REFERENCES orderentry(id),
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  event_ref varchar(255) NOT NULL,
  venue_ref varchar(255),
  term_ref varchar(255) NOT NULL,
  place_ref varchar(255) NOT NULL,
  variant_ref varchar(255) NOT NULL,
  entry_at timestamptz NOT NULL,
  quantity integer NOT NULL CHECK (quantity > 0),
  retail_total_minor integer NOT NULL CHECK (retail_total_minor > 0),
  provider_total numeric(16,2) CHECK (provider_total > 0),
  provider_order_ref varchar(255),
  reservation_expires_at timestamptz,
  paid_at timestamptz,
  paid_minor integer,
  state varchar(32) NOT NULL,
  updated_at timestamptz NOT NULL,
  next_check_at timestamptz NOT NULL,
  processing boolean NOT NULL DEFAULT false,
  CONSTRAINT external_ticket_checkout_provider_order_unique
    UNIQUE(provider_code, environment, provider_order_ref)
);

CREATE INDEX IF NOT EXISTS external_ticket_checkout_work_idx
  ON external_ticket_checkout(state, next_check_at);

CREATE TABLE IF NOT EXISTS external_issued_ticket (
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  environment varchar(32) NOT NULL,
  ticket_ref varchar(255) NOT NULL,
  order_id bigint NOT NULL REFERENCES external_ticket_checkout(order_id),
  access_code varchar(255) NOT NULL,
  PRIMARY KEY(provider_code, environment, ticket_ref)
);
CREATE INDEX IF NOT EXISTS external_issued_ticket_order_idx ON external_issued_ticket(order_id);

COMMIT;
