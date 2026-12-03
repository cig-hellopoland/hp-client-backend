"""Read-only diagnostic regression tests: Docker is replaced by local fixtures."""
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location('diagnostic', Path(__file__).with_name('diagnose-payment.py'))
DIAGNOSTIC = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DIAGNOSTIC)
IDENTITY = {'name': '/hello_poland_tst', 'mounts': [
    {'Destination': DIAGNOSTIC.PROPERTIES, 'Source': DIAGNOSTIC.TST_PROPERTIES_SOURCE,
     'Type': 'bind', 'RW': False}]}


class DiagnosticTest(unittest.TestCase):
    def run_diagnostic(self, identity=None, database=''):
        commands = []
        def fake_run(args):
            commands.append(args)
            if args[1] == 'info':
                return ''
            if args[1] == 'inspect':
                return json.dumps(identity if identity is not None else IDENTITY)
            if args[1] == 'exec':
                return ('tpay.apiUrl=https\\://openapi.sandbox.tpay.com\n'
                        'tpay.clientId=private-id\ntpay.clientSecret=private-secret\n' + database)
            if args[1] == 'logs':
                return ('External checkout 787 requires review (OPEN_PAYMENT, EJBException)\n'
                        'TPAY /oauth/auth status=401\n'
                        'TPAY /transactions request=private-payer@example.test\n'
                        'TPAY /transactions body=private-token\n'
                        'Caused by: java.lang.RuntimeException: private-secret\n')
            raise AssertionError(args)
        original = DIAGNOSTIC.run
        DIAGNOSTIC.run = fake_run
        output = io.StringIO()
        try:
            with contextlib.redirect_stdout(output):
                DIAGNOSTIC.main()
        finally:
            DIAGNOSTIC.run = original
        return output.getvalue(), commands

    def test_missing_database_override_is_allowed_for_verified_tst_mount(self):
        output, commands = self.run_diagnostic()
        self.assertIn('TST_DATABASE_IN_RUNTIME_OVERRIDE: NOT_SPECIFIED', output)
        self.assertIn('RUNTIME_OVERRIDE_TPAY_SANDBOX_URL: YES', output)
        self.assertIn('ORDER_787_REVIEW', output)
        self.assertTrue(any(command[1] == 'logs' for command in commands))

    def test_explicit_tst_database_is_allowed(self):
        output, _ = self.run_diagnostic(database='jakarta.persistence.jdbc.database=hellopoland_tst\n')
        self.assertIn('TST_DATABASE_IN_RUNTIME_OVERRIDE: YES', output)

    def test_different_explicit_database_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, 'different database'):
            self.run_diagnostic(database='jakarta.persistence.jdbc.database=hellopoland\n')

    def test_wrong_container_is_rejected(self):
        identity = copy.deepcopy(IDENTITY)
        identity['name'] = '/hello_poland_prod'
        with self.assertRaises(RuntimeError):
            self.run_diagnostic(identity)

    def test_wrong_mount_is_rejected(self):
        for field, value in (('Source', '/srv/hpl/prod/config/production.properties'),
                             ('RW', True), ('Type', 'volume')):
            identity = copy.deepcopy(IDENTITY)
            identity['mounts'][0][field] = value
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                self.run_diagnostic(identity)

    def test_private_data_is_not_printed(self):
        output, _ = self.run_diagnostic()
        self.assertNotIn('private-', output)
        self.assertNotIn('@example.test', output)
        self.assertIn('endpoint=oauth/auth status=401', output)
        self.assertIn('java.lang.RuntimeException', output)


if __name__ == '__main__':
    unittest.main()
