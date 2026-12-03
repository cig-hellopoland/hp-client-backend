#!/usr/bin/env python3
"""Read-only TST payment diagnostics; never print raw properties or log bodies."""
import json
import re
import subprocess
import sys

CONTAINER = 'hello_poland_tst'
PROPERTIES = '/opt/jboss/wildfly/standalone/deployments/local.runtime.properties'
TST_PROPERTIES_SOURCE = '/srv/hpl/tst/config/hpl-tst.config.properties'


def verify_target(identity):
    if identity.get('name') != '/' + CONTAINER:
        raise RuntimeError('STOP: expected the named TST backend container')
    mounts = [mount for mount in identity.get('mounts', []) if mount.get('Destination') == PROPERTIES]
    if len(mounts) != 1 or mounts[0].get('Type') != 'bind' or mounts[0].get('RW') is not False \
            or mounts[0].get('Source') != TST_PROPERTIES_SOURCE:
        raise RuntimeError('STOP: expected the known read-only TST configuration mount')


def run(args):
    result = subprocess.run(args, capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=60)
    if result.returncode:
        raise RuntimeError('Cannot read the named TST container; raw output omitted')
    return result.stdout + result.stderr


def configuration(raw):
    values = {}
    for line in raw.splitlines():
        if not line.strip() or line.lstrip().startswith(('#', '!')):
            continue
        pair = re.match(r'^\s*([^\s=:]+)\s*[=:]\s*(.*)$', line)
        if pair:
            values[pair.group(1)] = pair.group(2).strip().replace('\\:', ':')
    return values


def report_logs(raw):
    found = set()
    for line in raw.splitlines():
        worker = re.search(r'External checkout (\d+) requires review \(([A-Z_]+), ([A-Za-z0-9_.$]+)\)', line)
        if worker:
            found.add('ORDER_' + worker.group(1) + '_REVIEW: stage=' + worker.group(2) + ' exception=' + worker.group(3))
        if 'Testowe zamówienie wymaga sandboxa TPay.' in line:
            found.add('TPAY_SANDBOX_REQUIRED_EXCEPTION_FOUND')
        if 'Nie można rozpocząć płatności dla tego zamówienia.' in line:
            found.add('ORDER_PAYMENT_STATE_EXCEPTION_FOUND')
        price = re.search(r'TPAY createPayment: orderId=(\d+) sightEntries=(-?\d+) orderEntries=(\d+) amount=(\d+)', line)
        if price:
            found.add('ORDER_' + price.group(1) + '_PAYMENT: sightEntries=' + price.group(2) + ' entries=' + price.group(3) + ' amountMinor=' + price.group(4))
        for error in ('java.net.ConnectException', 'java.net.http.HttpTimeoutException',
                      'javax.net.ssl.SSLHandshakeException', 'jakarta.persistence.PersistenceException'):
            if error in line:
                found.add('ERROR_CLASS_IN_TST_LOGS: ' + error)
        # Status codes contain no payer data; they may include other TST orders.
        status = re.search(r'TPAY /(transactions|oauth/auth) status=(\d{3})\b', line)
        if status:
            found.add('TPAY_HTTP_STATUS_IN_TST_LOGS: endpoint=' + status.group(1) + ' status=' + status.group(2))
        missing_token = re.search(r'TPAY oauth missing access_token; status=(\d{3})\b', line)
        if missing_token:
            found.add('TPAY_OAUTH_MISSING_TOKEN_IN_TST_LOGS: status=' + missing_token.group(1))
        cause = re.search(r'Caused by:\s+([A-Za-z0-9_.$]+(?:Exception|Error))\b', line)
        if cause:
            found.add('CAUSE_CLASS_IN_TST_LOGS: ' + cause.group(1))
        frame = re.search(r'\bat\s+([A-Za-z0-9_.$/-]+(?:OrderService|TPayClient|BiledoTicketAdapter|ExternalCheckoutWorker)[A-Za-z0-9_.$]*\([A-Za-z0-9_.$]+\.java:\d+\))', line)
        if frame:
            found.add('PAYMENT_STACK_FRAME_IN_TST_LOGS: ' + frame.group(1))
    for message in sorted(found):
        print(message)
    if not found:
        print('NO_MATCHING_LOG_SUMMARY: the current container may have rotated or older logs')


def main():
    print('PAYMENT_DIAGNOSTIC_VERSION: 20261203-r2')
    try:
        run(['docker', 'info'])
        docker = ['docker']
    except RuntimeError:
        docker = ['sudo', '-n', 'docker']
    identity = json.loads(run([*docker, 'inspect', '--type', 'container', '--format',
        '{"name":{{json .Name}},"mounts":{{json .Mounts}}}', CONTAINER]))
    verify_target(identity)
    print('TST_CONTAINER_AND_CONFIG_MOUNT: OK')
    values = configuration(run([*docker, 'exec', CONTAINER, 'cat', PROPERTIES]))
    database = values.get('jakarta.persistence.jdbc.database')
    if database is not None and database != 'hellopoland_tst':
        raise RuntimeError('STOP: runtime override explicitly names a different database')
    print('TST_DATABASE_IN_RUNTIME_OVERRIDE:', 'NOT_SPECIFIED' if database is None else 'YES')
    api = values.get('tpay.apiUrl')
    print('RUNTIME_OVERRIDE_TPAY_SANDBOX_URL:', 'MISSING' if api is None else
          'YES' if api.rstrip('/') == 'https://openapi.sandbox.tpay.com' else 'NO')
    for key in ('tpay.clientId', 'tpay.clientSecret'):
        print(key + ' configured in runtime override:', 'YES' if values.get(key) else 'NO')
    report_logs(run([*docker, 'logs', '--since', '60m', '--tail', '15000', CONTAINER]))
    print('Scope: named TST runtime override and selected log metadata. No reservation or payment requests performed.')


if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as failure:
        sys.exit(str(failure) if isinstance(failure, RuntimeError) else 'Read failed; raw output omitted')
