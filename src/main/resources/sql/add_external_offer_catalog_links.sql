BEGIN;
SELECT pg_advisory_xact_lock(72841069421);
CREATE TABLE IF NOT EXISTS external_offer_link (
  provider_code varchar(48) NOT NULL REFERENCES ticket_provider(code),
  environment varchar(32) NOT NULL,
  partner_ref varchar(255) NOT NULL,
  event_ref varchar(255) NOT NULL,
  venue_ref varchar(255) NOT NULL DEFAULT '',
  offer_id bigint NOT NULL UNIQUE REFERENCES sightevent(id),
  PRIMARY KEY(provider_code, environment, partner_ref, event_ref, venue_ref)
);
-- Constraints deliberately reject ambiguous historic mappings instead of choosing an offer.
INSERT INTO external_offer_link(provider_code,environment,partner_ref,event_ref,venue_ref,offer_id)
SELECT DISTINCT t.provider_code,t.environment,t.partner_ref,t.event_ref,coalesce(t.venue_ref,''),t.offer_id
FROM external_ticket_option t JOIN sightevent o ON o.id=t.offer_id AND o.ticket_provider_code=t.provider_code
WHERE NOT EXISTS (SELECT 1 FROM external_offer_link l WHERE l.provider_code=t.provider_code
  AND l.environment=t.environment AND l.partner_ref=t.partner_ref AND l.event_ref=t.event_ref
  AND l.venue_ref=coalesce(t.venue_ref,'') AND l.offer_id=t.offer_id);
COMMIT;
