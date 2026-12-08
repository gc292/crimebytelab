#!/usr/bin/env bash
# Runs the servers and the Employee CLI on this machine, without VMs.
# With --debug, also shows certificates, sessions and cookies as they are used.
# With --serve, only starts the servers (prints STACK-READY) and waits to be stopped: tests/integration.sh uses it.
# Needs `make pki`, `mvn clean package` and the PostgreSQL server programs (PGBIN names their folder).
# Server logs, the database and the evidence files go to target/local/.
set -euo pipefail
cd -- "$(dirname -- "$0")/../.."
root=$PWD
logs=$root/target/local
mkdir -p "$logs"
if [[ ${1:-} == --debug ]]; then
    export DEBUG=true
fi
serve=false
[[ ${1:-} == --serve ]] && serve=true

# start <module> <port>: each server uses the certificate of its own VM
start() {
    (
        set -a
        # The generated environment file is available only after make pki.
        # shellcheck source=/dev/null
        . "$root/pki/vms/$1/keystore.env"
        # Pass each service its own settings without changing the parent shell.
        exec env \
            TLS_DIR="$root"/pki/vms/"$1" \
            TLS_NAME="$1" \
            PORT="$2" \
            JWT_PUBLIC_KEY="$root"/pki/vms/auth-server/jwt-public.pem \
            AUTH_URL=https://localhost:9444 \
            KEY_VAULT_URL=https://localhost:9446 \
            AUTH_STATE_FILE="$logs"/auth-state.json \
            DB_URL=jdbc:postgresql://127.0.0.1:"$db_port"/cases \
            DB_PASSWORD=unused-locally \
            EVIDENCE_DIR="$logs"/evidence \
            CASES_URL=https://localhost:9445 \
            java -jar "$root/apps/$1/target/$1-1.0-SNAPSHOT.jar"
    ) >"$logs/$1.log" 2>&1 &
    pids+=($!)
    for _ in $(seq 100); do
        grep -q 'Listening on' "$logs/$1.log" && return
        kill -0 $! 2>/dev/null || break
        sleep 0.2
    done
    printf '%s did not start, see %s\n' "$1" "$logs/$1.log" >&2
    exit 1
}

# a private PostgreSQL for this test, on loopback and without passwords
# Prefer an explicit PostgreSQL directory, then PATH, then installed versions.
pgbin=${PGBIN:-}
if [[ -z $pgbin ]]; then
    pg_ctl_path=$(command -v pg_ctl || true)
    if [[ -z $pg_ctl_path ]]; then
        for candidate in /usr/lib/postgresql/*/bin/pg_ctl; do
            [[ ! -x $candidate ]] || pg_ctl_path=$candidate
        done
    fi
    pgbin=$(dirname -- "${pg_ctl_path:-.}")
fi
if [[ ! -x $pgbin/pg_ctl ]]; then
    printf 'PostgreSQL not found: install it (sudo apt install postgresql) or set PGBIN\n' >&2
    exit 1
fi
db_port=${DB_PORT:-5433}
data=$logs/pgdata
[[ -f $data/PG_VERSION ]] || "$pgbin/initdb" -D "$data" -U postgres -A trust >"$logs/initdb.log"
"$pgbin/pg_ctl" -D "$data" -l "$logs/postgres.log" -w -o "-p $db_port -h 127.0.0.1 -k ''" start >/dev/null

pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true; "$pgbin/pg_ctl" -D "$data" -m fast stop > /dev/null' EXIT

sql() { "$pgbin/psql" -q -v ON_ERROR_STOP=1 -h 127.0.0.1 -p "$db_port" -U postgres "$@"; }
[[ $(sql -d postgres -tAc "SELECT 1 FROM pg_roles WHERE rolname = 'case_manager'") == 1 ]] ||
    sql -d postgres -c 'CREATE ROLE case_manager LOGIN'
[[ $(sql -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = 'cases'") == 1 ]] ||
    sql -d postgres -c 'CREATE DATABASE cases'
# no seed: its cases have placeholder keys, which the Key Vault cannot unwrap
PGOPTIONS='-c client_min_messages=warning' sql -d cases -f infra/sql/case-manager-database/schema.sql

start key-vault 9446
start auth-server 9444
start case-manager-server 9445
start employee-ui-server 9443

if [[ ${DEBUG:-} == true ]]; then
    # show the servers' debug lines in this terminal, next to the CLI's
    for log in "$logs"/*.log; do
        tail -n 0 -F "$log" > >(grep --line-buffered '^\[DEBUG') 2>/dev/null &
        pids+=($!)
    done
fi

if $serve; then
    echo STACK-READY
    wait "${pids[@]}"
    exit 0
fi

printf 'Users: bob (manager), charlie (examiner). Password: test\n'
set -a
# The generated environment file is available only after make pki.
# shellcheck source=/dev/null
. "$root/pki/vms/employee/keystore.env"
# Use the signing key of the user who logs in.
env TLS_DIR="$root/pki/vms/employee" \
    SERVER_URL=https://localhost:9443 \
    SIGNING_DIR="$root/pki/employees" \
    sh apps/employee-cli/target/appassembler/bin/employee-cli
