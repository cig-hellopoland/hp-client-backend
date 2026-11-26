#!/usr/bin/env python3
"""Read-only TST configuration inspection. Never prints credentials."""
import argparse
import json
import subprocess
import sys


def run(args):
    return subprocess.run(args, check=True, capture_output=True, text=True, timeout=30).stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--checkout-enabled', action='store_true', help='Also require the sandbox sale flag before checkout tests')
    args = parser.parse_args()
    try:
        run(['docker', 'info'])
        docker = ['docker']
    except subprocess.CalledProcessError:
        docker = ['sudo', '-n', 'docker']
    hp = json.loads(run([*docker, 'inspect', 'hello_poland_tst']))[0]
    env = dict(item.split('=', 1) for item in hp['Config'].get('Env', []) if '=' in item)
    checks = {
        'BILEDO_ENVIRONMENT=sandbox': env.get('BILEDO_ENVIRONMENT') == 'sandbox',
        'BILEDO_CLIENT_UUID configured': bool(env.get('BILEDO_CLIENT_UUID')),
        'BILEDO_CLIENT_KEY configured': bool(env.get('BILEDO_CLIENT_KEY')),
    }
    print('BILEDO checkout flag:', 'ENABLED' if env.get('BILEDO_ENABLE_SANDBOX_CHECKOUT', '').lower() == 'true' else 'DISABLED')
    if args.checkout_enabled:
        checks['BILEDO_ENABLE_SANDBOX_CHECKOUT=true'] = env.get('BILEDO_ENABLE_SANDBOX_CHECKOUT', '').lower() == 'true'
    path = '/opt/jboss/wildfly/standalone/deployments/local.runtime.properties'
    # Inspect only the named TST container's override file; do not print raw properties.
    raw = run([*docker, 'exec', 'hello_poland_tst', 'cat', path])
    values = {}
    for line in raw.splitlines():
        stripped = line.strip()
        if stripped and not stripped.startswith(('#', '!')) and '=' in line:
            key, value = line.split('=', 1)
            values[key.strip()] = value.strip()
    checks.update({
        'TPay sandbox URL in local override': values.get('tpay.apiUrl', '').rstrip('/') == 'https://openapi.sandbox.tpay.com',
        'TPay clientId configured in override': bool(values.get('tpay.clientId')),
        'TPay clientSecret configured in override': bool(values.get('tpay.clientSecret')),
        'SMTP enabled in override': values.get('mail.smtp.enabled', '').lower() == 'true',
        'mail redirected to tst@hello-poland.pl': values.get('mail.redirect.all.to', '').lower() == 'tst@hello-poland.pl',
        'TST database in override': values.get('jakarta.persistence.jdbc.database') == 'hellopoland_tst',
        'base.url points to TST': values.get('base.url', '').rstrip('/') == 'https://t1.api.hello-poland.pl/v1',
        'TPay return points to TST': values.get('tpay.redirectUrl', '').rstrip('/') == 'https://t1.hello-poland.pl',
    })
    for label, good in checks.items():
        print(('OK   ' if good else 'CHECK ') + label)
    print('Scope: Docker env and local.runtime.properties only; check the effective TST build/runtime configuration too.')
    if not all(checks.values()):
        sys.exit(1)


if __name__ == '__main__':
    try:
        main()
    except (subprocess.CalledProcessError, OSError, ValueError, subprocess.TimeoutExpired):
        sys.exit('STOP: cannot inspect the expected TST configuration; raw configuration was not printed.')
