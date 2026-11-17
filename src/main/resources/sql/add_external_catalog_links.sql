BEGIN;
ALTER TABLE partner ALTER COLUMN hpttoken DROP NOT NULL;
ALTER TABLE external_ticket_option
  ADD COLUMN IF NOT EXISTS sync_status varchar(32),
  ADD COLUMN IF NOT EXISTS synced_at timestamptz;
CREATE TABLE IF NOT EXISTS external_partner_link (
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  partner_id bigint NOT NULL REFERENCES partner(id),
  PRIMARY KEY (provider_code, environment, partner_ref)
);
CREATE TABLE IF NOT EXISTS external_venue_link (
  provider_code varchar(48) NOT NULL,
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  venue_ref varchar(255) NOT NULL,
  sight_id bigint NOT NULL REFERENCES sight(id),
  PRIMARY KEY (provider_code, environment, partner_ref, venue_ref),
  FOREIGN KEY (provider_code, environment, partner_ref)
    REFERENCES external_partner_link(provider_code, environment, partner_ref)
);
COMMIT;
