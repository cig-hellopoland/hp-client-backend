BEGIN;
ALTER TABLE sightevent
  ADD COLUMN IF NOT EXISTS google_export_enabled boolean NOT NULL DEFAULT false;
COMMIT;
