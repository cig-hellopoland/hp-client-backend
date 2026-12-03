#!/usr/bin/env python3
"""Read-only TST payment diagnostics for order 785; never print raw properties or log bodies."""
import re
import subprocess
import sys

CONTAINER = 'hello_poland_tst'
PROPERTIES = '/opt/jboss/wildfly/standalone/deployments/local.runtime.properties'


def run(args):
    result = subprocess.run(args, capture_output=True, text=True, timeout=60)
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
        worker = re.search(r'External checkout 785 requires review \(([A-Z_]+), ([A-Za-z0-9_.$]+)\)', line)
        if worker:
            found.add('ORDER_785_REVIEW: stage=' + worker.group(1) + ' exception=' + worker.group(2))
        if 'Testowe zamówienie wymaga sandboxa TPay.' in line:
            found.add('TPAY_SANDBOX_REQUIRED_EXCEPTION_FOUND')
        if 'Nie można rozpocząć płatności dla tego zamówienia.' in line:
            found.add('ORDER_PAYMENT_STATE_EXCEPTION_FOUND')
        price = re.search(r'TPAY createPayment: orderId=785 sightEntries=(-?\d+) orderEntries=(\d+) amount=(\d+)', line)
        if price:
            found.add('ORDER_785_PAYMENT: sightEntries=' + price.group(1) + ' entries=' + price.group(2) + ' amountMinor=' + price.group(3))
        for error in ('java.net.ConnectException', 'java.net.http.HttpTimeoutException',
                      'javax.net.ssl.SSLHandshakeException', 'jakarta.persistence.PersistenceException'):
            if error in line:
                found.add('ERROR_CLASS_IN_TST_LOGS: ' + error)
        # Status codes contain no payer data; they may include other TST orders.
        status = re.search(r'TPAY /transactions status=(\d{3})\b', line)
        if status:
            found.add('TPAY_HTTP_STATUS_IN_TST_LOGS: ' + status.group(1))
    for message in sorted(found):
        print(message)
    if not found:
        print('NO_MATCHING_LOG_SUMMARY: the current container may have rotated or older logs')


def main():
    try:
        run(['docker', 'info'])
        docker = ['docker']
    except RuntimeError:
        docker = ['sudo', '-n', 'docker']
    values = configuration(run([*docker, 'exec', CONTAINER, 'cat', PROPERTIES]))
    if values.get('jakarta.persistence.jdbc.database') != 'hellopoland_tst':
        raise RuntimeError('STOP: expected hellopoland_tst in the named runtime override')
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
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        sys.exit(str(failure) if isinstance(failure, RuntimeError) else 'Read failed; raw output omitted')
