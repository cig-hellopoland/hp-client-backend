#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
mode=${1:-check}
case "$mode" in check|apply|verify) ;; *) echo 'Usage: bash migrate-tst.sh check|apply|verify' >&2; exit 2;; esac
[[ $# -le 1 ]] || exit 2
sha256sum --check --strict SHA256SUMS
psql_cmd=(sudo -n -u postgres psql -X --set=ON_ERROR_STOP=1 --dbname=hellopoland_tst)
if [[ $(id -un) == postgres ]]; then psql_cmd=(psql -X --set=ON_ERROR_STOP=1 --dbname=hellopoland_tst); fi
if [[ "$mode" == check ]]; then
  "${psql_cmd[@]}" < 00_preflight.sql
  echo 'PREFLIGHT_OK_TST; no database changes'
elif [[ "$mode" == verify ]]; then
  "${psql_cmd[@]}" < 20_verify.sql
  echo 'VERIFY_OK_TST'
else
  "${psql_cmd[@]}" < 00_preflight.sql
  docker_cmd=(docker)
  if ! docker info >/dev/null 2>&1; then docker_cmd=(sudo -n docker); fi
  running=$("${docker_cmd[@]}" inspect --format '{{.State.Running}}' hello_poland_tst)
  [[ "$running" == false ]] || { echo 'STOP: stop hello_poland_tst before migration; do not stop HT/PROD.' >&2; exit 1; }
  mkdir -p "$HOME/tmp"
  backup=$(mktemp -d "$HOME/tmp/hp-biledo-tst-db-backup-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXXXX")
  sudo -n -u postgres pg_dump --format=custom --dbname=hellopoland_tst > "$backup/hellopoland_tst.before.dump"
  test -s "$backup/hellopoland_tst.before.dump"
  pg_restore --list "$backup/hellopoland_tst.before.dump" > "$backup/contents.txt"
  (cd "$backup" && sha256sum hellopoland_tst.before.dump > SHA256SUMS)
  printf 'BACKUP_OK %s\n' "$backup"
  "${psql_cmd[@]}" < 10_apply.sql
  "${psql_cmd[@]}" < 20_verify.sql
  echo 'MIGRATIONS_OK_TST; deploy the prepared HP backend next'
fi
