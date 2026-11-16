BEGIN;

CREATE TABLE IF NOT EXISTS ticket_provider (
  code varchar(48) PRIMARY KEY,
  display_name varchar(120) NOT NULL,
  CONSTRAINT ticket_provider_code_format CHECK (code ~ '^[A-Z][A-Z0-9_]{0,47}$'),
  CONSTRAINT ticket_provider_display_name_not_blank CHECK (btrim(display_name) <> '')
);

INSERT INTO ticket_provider (code, display_name)
VALUES ('HELLOTICKET', 'HelloTicket'), ('BILEDO', 'Biledo')
ON CONFLICT (code) DO NOTHING;

ALTER TABLE sightevent ADD COLUMN IF NOT EXISTS ticket_provider_code varchar(48);

DO $$
BEGIN
  IF NOT EXISTS (
    SELECT FROM pg_constraint
    WHERE conrelid = 'sightevent'::regclass
      AND conname = 'sightevent_ticket_provider_fk'
  ) THEN
    ALTER TABLE sightevent
      ADD CONSTRAINT sightevent_ticket_provider_fk
      FOREIGN KEY (ticket_provider_code) REFERENCES ticket_provider (code);
  END IF;
END
$$;

UPDATE sightevent AS offer
SET ticket_provider_code = 'HELLOTICKET'
FROM portal
WHERE offer.portal_id = portal.id
  AND portal.type = 'HELLOTICKET_CLOUD_1'
  AND offer.ticket_provider_code IS NULL;

COMMIT;
