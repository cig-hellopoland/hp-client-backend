-- HP 2.0.20.43, after external_offer_link. Run as the HP schema owner.
BEGIN;
SET LOCAL lock_timeout='5s';
CREATE TABLE IF NOT EXISTS biledo_period_import (
  id uuid PRIMARY KEY,
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  venue_ref varchar(255) NOT NULL,
  sight_id bigint NOT NULL REFERENCES sight(id),
  phase varchar(24) NOT NULL,
  action varchar(16) NOT NULL,
  revision bigint NOT NULL DEFAULT 1,
  data text NOT NULL,
  next_run timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS biledo_import_queue ON biledo_period_import(environment,phase,next_run);
CREATE INDEX IF NOT EXISTS biledo_import_history ON biledo_period_import(environment,sight_id,created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS biledo_import_auto ON biledo_period_import(environment,partner_ref,venue_ref)
  WHERE next_run IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS biledo_import_busy ON biledo_period_import(environment,partner_ref,venue_ref)
  WHERE phase IN ('QUEUED','RUNNING');
ALTER TABLE external_ticket_option ADD COLUMN IF NOT EXISTS period_import_id uuid REFERENCES biledo_period_import(id);
ALTER TABLE external_ticket_option ADD COLUMN IF NOT EXISTS period_rule varchar(64);
CREATE INDEX IF NOT EXISTS biledo_import_items ON external_ticket_option(period_import_id) WHERE period_import_id IS NOT NULL;
COMMIT;
