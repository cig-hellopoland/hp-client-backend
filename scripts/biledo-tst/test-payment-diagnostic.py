"""Read-only diagnostic regression tests: Docker is replaced by local fixtures."""
import contextlib
import copy
import importlib.util
import io
import json
import subprocess
from pathlib import Path
import unittest
from unittest.mock import patch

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
                DIAGNOSTIC.main([])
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

    def test_oauth_probe_uses_container_jdk_without_transaction_or_log_requests(self):
        calls = []
        def fake_run(args, data=None):
            calls.append((args, data))
            if args[1] == 'info':
                return ''
            if args[1] == 'inspect':
                return json.dumps(IDENTITY)
            if 'cat' in args:
                return 'tpay.apiUrl=https\\://openapi.sandbox.tpay.com\ntpay.clientId=runtime-fixture-client-8646\ntpay.clientSecret=runtime-fixture-secret-4935\n'
            if 'sh' in args:
                return 'OAUTH_BASIC: HTTP=403\nOAUTH_FORM: HTTP=200 TOKEN_FIELD_PRESENT=true\n'
            raise AssertionError(args)
        original = DIAGNOSTIC.run
        DIAGNOSTIC.run = fake_run
        output = io.StringIO()
        try:
            with contextlib.redirect_stdout(output):
                DIAGNOSTIC.main(['--probe-oauth'])
        finally:
            DIAGNOSTIC.run = original
        result = output.getvalue()
        self.assertIn('OAUTH_FORM: HTTP=200', result)
        self.assertNotIn('private-', result)
        self.assertFalse(any('logs' in args for args, _ in calls))
        java = [(args, data) for args, data in calls if 'sh' in args]
        self.assertEqual(len(java), 1)
        self.assertEqual(java[0][1], DIAGNOSTIC.OAUTH_PROBE_SOURCE)
        self.assertNotIn('private-', ' '.join(java[0][0]))
        self.assertNotIn('runtime-fixture-client-8646', java[0][1])
        self.assertNotIn('runtime-fixture-secret-4935', java[0][1])
        self.assertNotIn('runtime-fixture-', result)
        self.assertEqual('--both', java[0][0][-1])
        self.assertIn('mktemp', java[0][0][-3])
        self.assertIn('trap', java[0][0][-3])
        self.assertNotIn('/dev/stdin', java[0][0][-3])

    def test_support_uses_only_basic_and_omits_raw_body(self):
        config = 'tpay.apiUrl=https://openapi.sandbox.tpay.com\ntpay.clientId=private-id\ntpay.clientSecret=private-key\n'
        result = 'private-body\nOAUTH_BASIC: HTTP=403 CF_RAY=0123456789abcdef-WAW IP_IN_PAGE=192.0.2.9\n'
        output = io.StringIO()
        with patch.object(DIAGNOSTIC, 'run', side_effect=['',json.dumps(IDENTITY),config,result]) as run:
            with contextlib.redirect_stdout(output):
                DIAGNOSTIC.main(['--probe-support'])
        self.assertEqual(run.call_args.args[0][-1], '--basic')
        self.assertIn('CF_RAY=0123456789abcdef-WAW', output.getvalue())
        self.assertNotIn('private-', output.getvalue())

    def test_java_failure_has_specific_reason_and_no_raw_private_output(self):
        failed = subprocess.CompletedProcess(['docker'], 1, '', 'error: invalid source release: 21 private-token')
        with patch.object(DIAGNOSTIC.subprocess, 'run', return_value=failed):
            with self.assertRaises(RuntimeError) as failure:
                DIAGNOSTIC.run(['docker', 'exec'], 'fixed non-secret source')
        self.assertIn('JAVA_VERSION_UNSUPPORTED', str(failure.exception))
        self.assertNotIn('private-token', str(failure.exception))


if __name__ == '__main__':
    unittest.main()
