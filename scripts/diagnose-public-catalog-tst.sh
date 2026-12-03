#!/usr/bin/env bash
set -euo pipefail

# Read-only diagnostics: fixed TST endpoints, no login, orders or database writes.
CONTAINER="${1:-hello_poland_tst}"
case "$CONTAINER" in
  hello_poland_tst|hello_poland_tst__green) ;;
  *) echo 'STOP: expected a backend TST container' >&2; exit 2 ;;
esac
docker inspect --type container --format 'CONTAINER={{.Name}} RUNNING={{.State.Running}} IMAGE={{.Config.Image}}' "$CONTAINER"
SINCE="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "SINCE_UTC=$SINCE"
curl --silent --show-error --max-time 25 -o /dev/null -w 'GET sights WITH language HTTP=%{http_code}\n' \
  -H 'Content-Language: pl-PL' 'https://t1.api.hello-poland.pl/v1/market/sights' || true
curl --silent --show-error --max-time 25 -o /dev/null -w 'GET sights WITHOUT language HTTP=%{http_code}\n' \
  'https://t1.api.hello-poland.pl/v1/market/sights?city=__biledo_diagnostic_no_city__' || true
curl --silent --show-error --max-time 25 -o /dev/null -w 'POST personalized HTTP=%{http_code}\n' \
  -H 'Content-Language: pl-PL' -H 'Content-Type: application/json' \
  --data '{"sameCategorySightEventIds":[591]}' \
  'https://t1.api.hello-poland.pl/v1/market/sight-events/personalized?count=6' || true

docker logs --since "$SINCE" --tail 2000 --timestamps "$CONTAINER" 2>&1 | python3 -c '
import re, sys
lines = sys.stdin.read().splitlines()
selected = set()
for i, line in enumerate(lines):
    if re.search(r"Exception|Caused by:|ERROR|SQLState|WFLYEJB0034|RESTEASY", line):
        selected.update(range(max(0, i-2), min(len(lines), i+24)))
if not selected:
    print("NO_MATCHING_ERRORS: check that this container serves the TST URL")
for i in sorted(selected)[:350]:
    line = lines[i]
    if re.search(r"authorization|bearer|password|secret|client.?key|client.?uuid|cookie|access.?code|delivery.?token", line, re.I):
        print("[sensitive log line omitted]")
        continue
    line = re.sub(r"[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}", "[email]", line)
    line = re.sub(r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", "[token]", line)
    print(line)
'
