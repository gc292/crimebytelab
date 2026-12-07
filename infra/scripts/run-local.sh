#!/usr/bin/env bash
# Runs the servers (Auth and Case Manager with mocks) and the Employee CLI on this machine, without VMs.
# With --debug, also shows certificates, sessions and cookies as they are used.
# Needs `make pki` and `mvn clean package`. Server logs go to target/local/.
set -euo pipefail
cd -- "$(dirname -- "$0")/../.."
root=$PWD
logs=$root/target/local
mkdir -p "$logs"
if [[ ${1:-} == --debug ]]; then
    export DEBUG=true
fi

# start <module> <port>: each server uses the certificate of its own VM
start() {
    (
        set -a
        . "$root/pki/vms/$1/keystore.env"
        TLS_DIR=$root/pki/vms/$1
        TLS_NAME=$1
        PORT=$2
        MOCK=true
        # Auth finds its private key in its own TLS_DIR
        JWT_PUBLIC_KEY=$root/pki/vms/auth-server/jwt-public.pem
        AUTH_URL=https://localhost:9444
        CASES_URL=https://localhost:9445
        exec java -jar "$root/apps/$1/target/$1-1.0-SNAPSHOT.jar"
    ) > "$logs/$1.log" 2>&1 &
    pids+=($!)
    for _ in $(seq 100); do
        grep -q 'Listening on' "$logs/$1.log" && return
        kill -0 $! 2>/dev/null || break
        sleep 0.2
    done
    printf '%s did not start, see %s\n' "$1" "$logs/$1.log" >&2
    exit 1
}

pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true' EXIT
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

printf 'Mock users: bob (manager), charlie (examiner). Password: test\n'
set -a
. "$root/pki/vms/employee/keystore.env"
TLS_DIR=$root/pki/vms/employee
SERVER_URL=https://localhost:9443
sh apps/employee-cli/target/appassembler/bin/employee-cli
