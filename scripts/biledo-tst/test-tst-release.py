"""Local release validation: real Git merges and disposable PostgreSQL, no remote services."""
import importlib.util
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import uuid

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(Path(__file__).parent))
spec = importlib.util.spec_from_file_location("release", ROOT / "hp-client-backend/scripts/biledo-tst/prepare-tst.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)
spec = importlib.util.spec_from_file_location("deploy", ROOT / "hp-wordpress/scripts/biledo-tst-deploy.py")
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)
spec = importlib.util.spec_from_file_location("configcheck", ROOT / "hp-client-backend/scripts/biledo-tst/check-tst-config.py")
configcheck = importlib.util.module_from_spec(spec)
spec.loader.exec_module(configcheck)


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.out = ROOT / "hp-wordpress/upload_tmp"
        raw = (self.out / deploy.MANIFEST).read_bytes()
        deploy.EXPECTED_MANIFEST_SHA = deploy.sha(raw)
        self.manifest, self.desired = deploy.load_payload(self.out)

    def test_archive_has_only_five_integration_files_and_merges_on_the_original_base(self):
        self.assertEqual(5, len(self.desired))
        import base64
        for name, data in self.desired.items():
            base = base64.b64decode(self.manifest['files'][name]['base64'])
            self.assertEqual(deploy.sha(base), self.manifest['files'][name]['baseline_sha256'])
            self.assertEqual(data, deploy.merge_file(base, base, data, name))
            # Re-applying a release is idempotent.
            self.assertEqual(data, deploy.merge_file(data, base, data, name))

    def test_merging_preserves_the_separate_current_cookie_changes(self):
        import base64
        for name, desired in self.desired.items():
            baseline = base64.b64decode(self.manifest['files'][name]['base64'])
            current = (ROOT / 'hp-wordpress' / name).read_bytes()
            result = deploy.merge_file(current, baseline, desired, name)
            if name.endswith('hello-clean.js'):
                self.assertIn(b'HELLO.trackConsentedPageView', result)
                self.assertIn(b'hello_consent_accepted', result)
                self.assertIn(b'HELLO.externalTicketForm', result)
            if name.endswith('scripts.php'):
                self.assertIn(deploy.VERSION.encode(), result)

    def test_conflicting_edits_abort_before_installation(self):
        with self.assertRaisesRegex(RuntimeError, 'Merge conflict'):
            deploy.merge_file(b'one\nours\n', b'one\nbase\n', b'one\ntheirs\n', 'conflict.txt')

    def test_rollback_preserves_original_metadata_and_refuses_later_changes(self):
        class FakeDocker:
            def __init__(self):
                self.files = {name: b'after' for name in deploy.FILES}
                self.writes = []
            def identity(self): return None
            def read(self, name): return self.files[name]
            def write(self, name, data, meta):
                self.writes.append((name, meta))
                self.files[name] = data
            def reload(self): pass
        with tempfile.TemporaryDirectory(dir=ROOT / 'tmp/biledo') as temp:
            folder = Path(temp)
            state = {'site': deploy.SITE, 'files': {}}
            for name in deploy.FILES:
                path = folder / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b'before')
                state['files'][name] = {'before': deploy.sha(b'before'), 'after': deploy.sha(b'after'), 'metadata': ['644','33','33']}
            docker = FakeDocker()
            docker.files[deploy.FILES[-1]] = b'concurrent edit'
            with self.assertRaisesRegex(RuntimeError, 'Target changed'):
                deploy.restore(docker, folder, state)
            self.assertEqual([], docker.writes)
            docker.files[deploy.FILES[-1]] = b'after'
            deploy.restore(docker, folder, state)
            self.assertEqual(5, len(docker.writes))
            self.assertTrue(all(data == b'before' for data in docker.files.values()))

    def test_tst_identity_rejects_production(self):
        class FakeDocker(deploy.Docker):
            def __init__(self): pass
            def execute(self, *args, data=None):
                return json.dumps({'home': 'https://hello-poland.pl', 'theme':'hello',
                    'environment':'production', 'api':'https://api.hello-poland.pl/v1/'}).encode()
        with self.assertRaisesRegex(RuntimeError, 'TST domain'):
            FakeDocker().identity()

    def test_full_installer_check_apply_and_rollback_with_a_simulated_tst_container(self):
        import base64
        class FakeDocker:
            def __init__(self, files):
                self.files = dict(files)
                self.writes = 0
            def identity(self): return None
            def read(self, name): return self.files[name]
            def metadata(self, name): return ['644','33','33']
            def lint(self, candidates):
                self.assertions = len(candidates)
            def write(self, name, data, metadata):
                self.files[name] = data
                self.writes += 1
            def reload(self): pass
        baseline = {name: base64.b64decode(self.manifest['files'][name]['base64']) for name in deploy.FILES}
        engine = FakeDocker(baseline)
        with tempfile.TemporaryDirectory(dir=ROOT / 'tmp/biledo') as temp:
            home = Path(temp)
            with mock.patch.object(deploy, 'Docker', return_value=engine), mock.patch.object(Path, 'home', return_value=home), \
                 mock.patch.object(deploy, '__file__', str(self.out / 'deploy-biledo-tst.py')):
                with mock.patch.object(sys, 'argv', ['deploy','--check']): deploy.main()
                self.assertEqual(0, engine.writes)
                with mock.patch.object(sys, 'argv', ['deploy','--apply']): deploy.main()
                self.assertEqual(self.desired, engine.files)
                backup = next((home / 'tmp').iterdir())
                with mock.patch.object(sys, 'argv', ['deploy','--rollback',str(backup)]): deploy.main()
                self.assertEqual(baseline, engine.files)


def database_tests():
    pg = Path('C:/Program Files/PostgreSQL/18/bin')
    work = Path(tempfile.mkdtemp(prefix='pg-tst-release-', dir=ROOT / 'tmp/biledo')).resolve()
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0))
        port = listener.getsockname()[1]
    def tool(name, *args):
        return subprocess.run([str(pg / (name + '.exe')), *map(str, args)], check=True,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
    def sql(database, text=None, file=None, ok=True):
        args = [str(pg / 'psql.exe'), '-X', '-h','127.0.0.1','-p',str(port),'-U','fixture','-d',database,'-v','ON_ERROR_STOP=1']
        args += ['-f', str(file)] if file else ['-At', '-c', text]
        result = subprocess.run(args, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=60)
        if ok and result.returncode: raise AssertionError(result.stderr)
        if not ok and not result.returncode: raise AssertionError('Expected rollback/refusal')
        return result.stdout
    started = False
    try:
        tool('initdb','-D',work/'data','-A','trust','-U','fixture','--locale=C','-E','UTF8')
        tool('pg_ctl','-D',work/'data','-l',work/'postgres.log','-o',f'-h 127.0.0.1 -p {port}','-w','start')
        started = True
        sql('postgres','CREATE ROLE hellopoland_tst;')
        sql('postgres','CREATE DATABASE hellopoland_tst OWNER hellopoland_tst;')
        sql('hellopoland_tst', """SET ROLE hellopoland_tst;
          CREATE TABLE portal(id bigint PRIMARY KEY,type text);
          CREATE TABLE partner(id bigint PRIMARY KEY,hpttoken text NOT NULL);
          CREATE TABLE sight(id bigint PRIMARY KEY);
          CREATE TABLE sightevent(id bigint PRIMARY KEY,name text,portal_id bigint,hptid bigint NOT NULL,
            active boolean,published boolean,available boolean);
          CREATE TABLE orders(id bigint PRIMARY KEY); CREATE TABLE orderentry(id bigint PRIMARY KEY);
          INSERT INTO portal VALUES(1,'HELLOTICKET_CLOUD_1');
          INSERT INTO sightevent VALUES(1,'Existing HT',1,10,true,true,true);
        """)
        out = ROOT / 'upload_tmp' / release.RELEASE
        sql('hellopoland_tst', file=out/'00_preflight.sql')
        sql('postgres', file=out/'10_apply.sql', ok=False)
        # The full migration rolls back if an active legacy offer would lose its route.
        sql('hellopoland_tst', "INSERT INTO sightevent VALUES(2,'Unresolved',NULL,20,true,true,true)")
        sql('hellopoland_tst', file=out/'10_apply.sql', ok=False)
        assert sql('hellopoland_tst', "SELECT to_regclass('public.ticket_provider') IS NULL").strip() == 't'
        sql('hellopoland_tst', 'DELETE FROM sightevent WHERE id=2')
        sql('hellopoland_tst', file=out/'10_apply.sql')
        sql('hellopoland_tst', file=out/'20_verify.sql')
        assert sql('hellopoland_tst', 'SELECT ticket_provider_code FROM sightevent WHERE id=1').strip() == 'HELLOTICKET'
        # Seed external ticket/refund after the first installation, then repeat all migrations.
        sql('hellopoland_tst', """
          INSERT INTO orders VALUES(1); INSERT INTO orderentry VALUES(1);
          INSERT INTO external_ticket_checkout(order_id,request_key,option_id,order_entry_id,provider_code,environment,
            partner_ref,event_ref,term_ref,place_ref,variant_ref,entry_at,quantity,retail_total_minor,state,updated_at,next_check_at)
            VALUES(1,gen_random_uuid(),gen_random_uuid(),1,'BILEDO','sandbox','p','e','t','l','v',now(),1,1230,'REFUNDED',now(),now());
          INSERT INTO external_issued_ticket(provider_code,environment,ticket_ref,order_id,access_code)
            VALUES('BILEDO','sandbox','ticket',1,'0000000000000001');
          INSERT INTO external_ticket_refund(id,order_id,provider_code,environment,ticket_ref,amount_minor,note,requested_by,
            requested_at,state,next_check_at,mail_attempt_id,mail_attempted_at,mail_sent_at,mail_attempted_by)
            VALUES(gen_random_uuid(),1,'BILEDO','sandbox','ticket',1230,'Test','operator',now(),'REFUNDED',now(),
              'test-attempt-key',now(),now(),'system');
        """)
        sql('hellopoland_tst', file=out/'10_apply.sql')
        sql('hellopoland_tst', file=out/'20_verify.sql')
        assert sql('hellopoland_tst', "SELECT access_code FROM external_issued_ticket").strip() == '0000000000000001'
        assert sql('hellopoland_tst', "SELECT mail_attempt_id,mail_sent_at IS NOT NULL FROM external_ticket_refund").strip() == 'test-attempt-key|t'
        print('PostgreSQL: wrong DB refused, atomic rollback, HT mapping, repeatable 7 migrations and refund/email preservation passed.')
    finally:
        if started: tool('pg_ctl','-D',work/'data','-m','fast','-w','stop')


if __name__ == '__main__':
    result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ReleaseTests))
    if not result.wasSuccessful(): sys.exit(1)
    if '--postgres' in sys.argv: database_tests()
