"""Prepare local TST SQL and the five-file WP archive. Never connects to a server."""
import base64
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[3]
RELEASE = "2026-11-26-biledo-tst"
MIGRATIONS = (
    "add_ticket_provider_dictionary.sql", "add_external_ticket_sales.sql",
    "add_external_catalog_links.sql", "add_external_ticket_delivery.sql",
    "add_external_checkout_review.sql", "add_biledo_extended_sales.sql",
    "add_external_refund_delivery.sql", "add_external_offer_catalog_links.sql",
)
WP_FILES = (
    "themes/hello/assets/js/hello-clean.js", "themes/hello/lib/scripts.php",
    "themes/hello/templates/page-order.php", "themes/hello/templates/page-ticket.php",
    "themes/hello/templates/parts/tickets.php",
)
WP_BASE = "e13467bed5cf5a895f751eb3dd502ba67f2aeff5"
WP_SOURCE = "12ad598f8ac7d595c7c512260f0d7b44bb9c21fd"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def git(module, *args):
    return subprocess.run(["git", "-C", str(ROOT / module), *args], check=True, capture_output=True).stdout


def archive(path, files):
    with tarfile.open(path, "w:gz", format=tarfile.PAX_FORMAT) as handle:
        for name, data in files.items():
            info = tarfile.TarInfo(name)
            info.size, info.mode, info.mtime = len(data), 0o644, 0
            handle.addfile(info, io.BytesIO(data))


DB_GUARD = """DO $$ BEGIN
  IF current_database() <> 'hellopoland_tst' THEN
    RAISE EXCEPTION 'STOP: only hellopoland_tst is allowed';
  END IF;
  IF current_schema() <> 'public' THEN RAISE EXCEPTION 'STOP: expected public schema'; END IF;
END $$;
"""
BASE_CHECK = """DO $$ DECLARE item text; BEGIN
  FOREACH item IN ARRAY ARRAY['portal','partner','sight','sightevent','orders','orderentry'] LOOP
    IF to_regclass('public.' || item) IS NULL THEN RAISE EXCEPTION 'Missing HP table: %', item; END IF;
  END LOOP;
END $$;
SELECT current_database() AS database, current_user AS migration_role;
SELECT count(*) AS existing_ht_offers FROM sightevent o JOIN portal p ON o.portal_id=p.id
  WHERE p.type='HELLOTICKET_CLOUD_1';
-- Review these records before switching provider-based synchronization.
SELECT o.id, o.name, o.portal_id, o.hptid AS unresolved_legacy_offer
  FROM sightevent o LEFT JOIN portal p ON p.id=o.portal_id
  WHERE o.active AND o.published AND o.available AND o.hptid IS NOT NULL
    AND p.type IS DISTINCT FROM 'HELLOTICKET_CLOUD_1'
  ORDER BY o.id;
"""


def schema_check():
    expected = {
        "sightevent": ["ticket_provider_code"], "orders": ["ticket_provider_code"],
        "ticket_provider": ["code", "display_name"],
        "external_ticket_option": "id offer_id provider_code environment partner_ref event_ref venue_ref term_ref place_ref variant_ref entry_at ticket_name retail_price_minor enabled sync_status synced_at numbered capacity_limited place_group_ref".split(),
        "external_ticket_checkout": "order_id request_key option_id order_entry_id provider_code environment partner_ref event_ref venue_ref term_ref place_ref variant_ref entry_at quantity retail_total_minor provider_total provider_order_ref reservation_expires_at paid_at paid_minor state updated_at next_check_at processing delivery_token delivery_attempted_at delivery_sent_at review_reason numbered capacity_limited place_group_ref purchase_data accepted_at".split(),
        "external_partner_link": "provider_code environment partner_ref partner_id".split(),
        "external_venue_link": "provider_code environment partner_ref venue_ref sight_id".split(),
        "external_offer_link": "provider_code environment partner_ref event_ref venue_ref offer_id".split(),
        "external_issued_ticket": "provider_code environment ticket_ref order_id access_code provider_status seat_label".split(),
        "external_ticket_refund": "id order_id provider_code environment ticket_ref amount_minor note requested_by requested_at state payment_ref payment_attempted processing next_check_at mail_attempt_id mail_attempted_at mail_sent_at mail_attempted_by mail_review".split(),
    }
    values = ",\n".join("('%s','%s')" % (table, column) for table, columns in expected.items() for column in columns)
    return """DO $$ DECLARE missing text; BEGIN
  SELECT string_agg(v.t || '.' || v.c, ', ') INTO missing FROM (VALUES
""" + values + """
  ) AS v(t,c) WHERE NOT EXISTS (
    SELECT 1 FROM information_schema.columns i WHERE i.table_schema='public' AND i.table_name=v.t AND i.column_name=v.c);
  IF missing IS NOT NULL THEN RAISE EXCEPTION 'Missing migration fields: %', missing; END IF;
  IF (SELECT count(*) FROM ticket_provider WHERE code IN ('HELLOTICKET','BILEDO')) <> 2 THEN
    RAISE EXCEPTION 'Missing provider dictionary'; END IF;
  IF EXISTS (SELECT 1 FROM sightevent o JOIN portal p ON p.id=o.portal_id
    WHERE p.type='HELLOTICKET_CLOUD_1' AND o.ticket_provider_code IS DISTINCT FROM 'HELLOTICKET') THEN
    RAISE EXCEPTION 'STOP: an HT portal offer has a different provider'; END IF;
  IF EXISTS (SELECT 1 FROM sightevent WHERE active AND published AND available
    AND hptid IS NOT NULL AND ticket_provider_code IS NULL) THEN
    RAISE EXCEPTION 'STOP: active legacy offers have no provider; review preflight, do not guess'; END IF;
  IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND
    ((table_name='sightevent' AND column_name='hptid') OR (table_name='partner' AND column_name='hpttoken')) AND is_nullable <> 'YES') THEN
    RAISE EXCEPTION 'Missing nullable external-provider references'; END IF;
  IF EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_class t ON t.oid=c.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace
    WHERE n.nspname='public' AND t.relname IN ('external_ticket_option','external_ticket_checkout','external_partner_link',
      'external_venue_link','external_offer_link','external_issued_ticket','external_ticket_refund') AND NOT c.convalidated) THEN
    RAISE EXCEPTION 'An external-provider constraint is not validated'; END IF;
  SELECT string_agg(v.name, ', ') INTO missing FROM (VALUES
    ('external_ticket_option_offer_idx'),('external_ticket_checkout_work_idx'),
    ('external_issued_ticket_order_idx'),('external_ticket_delivery_token_idx'),
    ('external_issued_ticket_refund_scope_idx'),('external_ticket_refund_work_idx'),
    ('external_ticket_refund_payment_idx'),('external_ticket_refund_mail_idx')) AS v(name)
  WHERE NOT EXISTS (SELECT 1 FROM pg_index i JOIN pg_class x ON i.indexrelid=x.oid
    JOIN pg_namespace n ON x.relnamespace=n.oid WHERE n.nspname='public' AND x.relname=v.name AND i.indisvalid);
  IF missing IS NOT NULL THEN RAISE EXCEPTION 'Missing or invalid indexes: %', missing; END IF;
END $$;
SELECT ticket_provider_code, count(*) AS offers FROM sightevent GROUP BY ticket_provider_code ORDER BY 1;
SELECT state, count(*) AS checkout_count FROM external_ticket_checkout GROUP BY state ORDER BY state;
SELECT state, count(*) AS refund_count FROM external_ticket_refund GROUP BY state ORDER BY state;
"""


def migrations():
    out = ROOT / "upload_tmp" / RELEASE
    out.mkdir(parents=True, exist_ok=True)
    sources = out / "sources"
    sources.mkdir(exist_ok=True)
    parts, hashes = [], {}
    for index, name in enumerate(MIGRATIONS, 1):
        raw = git("hp-client-backend", "show", "HEAD:src/main/resources/sql/" + name)
        text = raw.decode("utf-8").replace("\r\n", "\n").strip()
        if not text.startswith("BEGIN;") or not text.endswith("COMMIT;"):
            raise RuntimeError("Unexpected migration transaction wrapper: " + name)
        parts.append("-- %02d %s\n%s\n" % (index, name, text[len("BEGIN;"):-len("COMMIT;")].strip()))
        (sources / ("%02d_" % index + name)).write_bytes(raw)
        hashes[name] = sha(raw)
    prefix = "BEGIN;\nSET LOCAL ROLE hellopoland_tst;\nSET LOCAL search_path=public;\nSET LOCAL lock_timeout='10s';\nSET LOCAL statement_timeout='10min';\n"
    readonly = "BEGIN READ ONLY;\nSET LOCAL ROLE hellopoland_tst;\nSET LOCAL search_path=public;\nSET LOCAL statement_timeout='2min';\n"
    (out / "00_preflight.sql").write_text(readonly + DB_GUARD + BASE_CHECK + "COMMIT;\n", encoding="utf-8", newline="\n")
    (out / "10_apply.sql").write_text(prefix + DB_GUARD + BASE_CHECK
        + "SELECT pg_advisory_xact_lock(hashtext('hp:biledo:tst:migrations'));\n"
        + "\n".join(parts) + schema_check() + "COMMIT;\n", encoding="utf-8", newline="\n")
    (out / "20_verify.sql").write_text(readonly + DB_GUARD + schema_check() + "COMMIT;\n", encoding="utf-8", newline="\n")
    for source, target in (("migrate-tst.sh", "migrate-tst.sh"), ("check-tst-config.py", "check-tst-config.py")):
        data = (ROOT / "hp-client-backend/scripts/biledo-tst" / source).read_bytes().replace(b"\r\n", b"\n")
        (out / target).write_bytes(data)
    manifest = {"target": "TST", "database": "hellopoland_tst", "backend_commit": git("hp-client-backend", "rev-parse", "HEAD").decode().strip(), "migration_source_sha256": hashes}
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    names = ["00_preflight.sql", "10_apply.sql", "20_verify.sql", "migrate-tst.sh", "check-tst-config.py", "manifest.json"]
    plan = ROOT / 'hellopoland-docs/operations/2026-11-26-biledo-plan-wdrozenia-tst.md'
    (out / 'README.md').write_bytes(plan.read_bytes())
    names.append('README.md')
    names += ["sources/" + path.name for path in sorted(sources.iterdir())]
    (out / "SHA256SUMS").write_text("".join(sha((out / name).read_bytes()) + "  " + name + "\n" for name in names), encoding="ascii")
    transport = out.parent / (RELEASE + '.tar.gz')
    archive(transport, {RELEASE + '/' + name: (out / name).read_bytes() for name in [*names, 'SHA256SUMS']})
    (out.parent / (transport.name + '.sha256')).write_text(sha(transport.read_bytes()) + '  ' + transport.name + '\n', encoding='ascii')
    return out


def wordpress():
    out = ROOT / "hp-wordpress/upload_tmp"
    out.mkdir(exist_ok=True)
    desired = {name: git("hp-wordpress", "show", WP_SOURCE + ":" + name) for name in WP_FILES}
    scripts = "themes/hello/lib/scripts.php"
    desired[scripts] = desired[scripts].replace(b"'20261124-biledo-extended'", b"'20261126-biledo-tst-r1'")
    name = "2026-11-26_hp-wordpress-biledo-tst.tar.gz"
    archive(out / name, desired)
    manifest = {"target": "TST", "archive": name, "archive_sha256": sha((out / name).read_bytes()),
                "source_commit": WP_SOURCE, "base_commit": WP_BASE, "files": {}}
    for path, data in desired.items():
        baseline = git("hp-wordpress", "show", WP_BASE + ":" + path)
        manifest["files"][path] = {"sha256": sha(data), "baseline_sha256": sha(baseline), "base64": base64.b64encode(baseline).decode("ascii")}
    raw = (json.dumps(manifest, indent=2) + "\n").encode("utf-8")
    (out / "2026-11-26_hp-wordpress-biledo-tst.manifest.json").write_bytes(raw)
    (out / (name + ".files")).write_text("\n".join(WP_FILES) + "\n", encoding="ascii")
    (out / (name + ".sha256")).write_text(manifest["archive_sha256"] + "  " + name + "\n", encoding="ascii")
    installer = (ROOT / "hp-wordpress/scripts/biledo-tst-deploy.py").read_text(encoding="utf-8")
    (out / "deploy-biledo-tst.py").write_text(installer.replace("__MANIFEST_SHA__", sha(raw)), encoding="utf-8", newline="\n")
    print("WP archive:", out / name)
    print("WP SHA256:", manifest["archive_sha256"])


def delivery_bundle():
    out = ROOT / 'upload_tmp'
    names = [RELEASE + '.tar.gz', RELEASE + '.tar.gz.sha256']
    files = {name: (out / name).read_bytes() for name in names}
    wp = ROOT / 'hp-wordpress/upload_tmp'
    for name in ['2026-11-26_hp-wordpress-biledo-tst.tar.gz',
                 '2026-11-26_hp-wordpress-biledo-tst.tar.gz.sha256',
                 '2026-11-26_hp-wordpress-biledo-tst.tar.gz.files',
                 '2026-11-26_hp-wordpress-biledo-tst.manifest.json', 'deploy-biledo-tst.py']:
        files[name] = (wp / name).read_bytes()
    files['PLAN-TST.md'] = (ROOT / 'hellopoland-docs/operations/2026-11-26-biledo-plan-wdrozenia-tst.md').read_bytes()
    path = out / '2026-11-26_biledo-tst-materialy.tar.gz'
    archive(path, files)
    (out / (path.name + '.sha256')).write_text(sha(path.read_bytes()) + '  ' + path.name + '\n', encoding='ascii')
    print('Complete TST material bundle:', path)


if __name__ == "__main__":
    for module in ("hp-client-backend", "hp-client-helpdesk-web", "hp-wordpress", "hellopoland-docs"):
        if git(module, "branch", "--show-current").strip() != b"codex/biledo-integration":
            raise SystemExit("Wrong branch: " + module)
    print("Migration scripts:", migrations())
    wordpress()
    delivery_bundle()
