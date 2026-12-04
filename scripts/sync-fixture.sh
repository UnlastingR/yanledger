#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_ENVIRONMENT:-}" != github-hosted ]]; then
    printf 'This disposable fixture runs only on a GitHub-hosted runner.\n' >&2
    exit 2
fi
fixture="${RUNNER_TEMP:?}/yanledger-sync-fixture"
project="yanledger-sync-ci-${GITHUB_RUN_ID:?}-${GITHUB_RUN_ATTEMPT:?}"
evidence="$PWD/android-evidence"
mkdir -p "$evidence"
export YANLEDGER_SECRETS_DIR="$fixture" YANLEDGER_UID="$(id -u)" YANLEDGER_GID="$(id -g)"
compose=(docker compose --project-name "$project" -f compose.yaml -f "$fixture/override.yaml")

case "${1:-}" in
    start)
        umask 077
        mkdir -p "$fixture"
        password="$(openssl rand -hex 32)"
        printf '%s\n' "$password" > "$fixture/db-password"
        alpha="$(printf '%064d' 0 | tr 0 a)"
        beta="$(printf '%064d' 0 | tr 0 b)"
        printf '[{"name":"fixture-a","token":"%s"},{"name":"fixture-b","token":"%s"}]\n' "$alpha" "$beta" > "$fixture/ledgers.json"
        openssl req -x509 -nodes -newkey rsa:2048 -days 1 -subj '/CN=localhost' \
            -addext 'subjectAltName=DNS:localhost' \
            -keyout "$fixture/tls-key.pem" -out "$fixture/tls-fullchain.pem" >/dev/null 2>&1
        cat > "$fixture/override.yaml" <<'YAML'
services:
  db:
    networks: [database, default]
    ports:
      - "127.0.0.1:55439:5432"
YAML
        docker compose -f compose.yaml config --format json |
            python3 -c 'import sys, json; c=json.load(sys.stdin); assert not c["services"]["db"].get("ports"); assert c["services"]["ledger"]["ports"][0]["host_ip"]=="127.0.0.1"; print("Verified production Compose has a private database and loopback HTTPS only")' |
            tee "$evidence/sync-compose.txt"
        "${compose[@]}" up --build --detach --wait --wait-timeout 90
        address="https://localhost:8787/v1/changes"
        for retry in $(seq 1 30); do
            code="$(curl --silent --cacert "$fixture/tls-fullchain.pem" -o /dev/null --write-out '%{http_code}' \
                --max-time 2 "$address" || true)"
            [[ "$code" == 401 ]] && break
            sleep 1
        done
        test "$code" = 401
        curl --fail --silent --show-error --cacert "$fixture/tls-fullchain.pem" \
            -H "Authorization: Bearer $alpha" --max-time 4 "$address" |
            python3 -c 'import json,sys; p=json.load(sys.stdin); assert len(p["ledgerId"])==36 and p["cursor"]==0 and p["changes"]==[]; print("Verified authenticated HTTPS against the Compose PostgreSQL service")' |
            tee -a "$evidence/sync-compose.txt"
        (cd server && YANLEDGER_TEST_DSN="postgres://yanledger:$password@127.0.0.1:55439/yanledger?sslmode=disable" \
            go test -race -v -timeout 90s ./...) | tee "$evidence/sync-go-test.txt"
        ;;
    stop)
        if [[ -f "$fixture/override.yaml" ]]; then
            "${compose[@]}" logs --no-color > "$evidence/sync-server.txt" 2>&1 || true
            "${compose[@]}" down --volumes --timeout 5
            rm -f "$fixture/db-password" "$fixture/ledgers.json" "$fixture/tls-key.pem"
        fi
        ;;
    *) exit 2 ;;
esac
