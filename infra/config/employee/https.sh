#!/usr/bin/env bash
set -euo pipefail

if [[ $EUID -ne 0 || -z ${SUDO_USER:-} || $SUDO_USER == root ]]; then
    printf 'Run with sudo from the Employee desktop user account.\n' >&2
    exit 1
fi
if [[ ${1:-} != "" && ${1:-} != "--check" ]]; then
    printf 'Usage: %s [--check]\n' "$0" >&2
    exit 1
fi

employee_home=$(getent passwd "$SUDO_USER" | cut -d: -f6)
tls_dir="$employee_home/tls"
ca_file="$employee_home/crimebytelab-infra-ca.crt"
for file in "$tls_dir/employee.key" "$tls_dir/employee.crt" "$ca_file"; do
    test -s "$file" || {
        printf 'Required file is missing or empty: %s\n' "$file" >&2
        exit 1
    }
done
openssl verify -CAfile "$ca_file" -purpose sslclient "$tls_dir/employee.crt"
key_public=$(openssl pkey -in "$tls_dir/employee.key" -pubout 2>/dev/null)
cert_public=$(openssl x509 -in "$tls_dir/employee.crt" -pubkey -noout)
test "$key_public" = "$cert_public"

# Preserve unrelated hosts entries and refuse conflicting mappings.
python3 - /etc/hosts <<'PY'
from pathlib import Path
import sys

for line in Path(sys.argv[1]).read_text().splitlines():
    fields = line.split("#", 1)[0].split()
    if "ui.crimebytelab.test" in fields[1:] and fields[0] != "10.10.90.1":
        raise SystemExit("Conflicting ui.crimebytelab.test entry in /etc/hosts.")
PY

if [[ ${1:-} == "--check" ]]; then
    printf 'Preflight checks passed.\n'
    exit 0
fi

if ! awk '
    {sub(/#.*/, "")}
    {for (i = 2; i <= NF; i++) if ($i == "ui.crimebytelab.test") found = 1}
    END {exit !found}
' /etc/hosts; then
    printf '\n10.10.90.1 ui.crimebytelab.test\n' >>/etc/hosts
fi
chmod 600 "$tls_dir/employee.key"

# Refresh the import bundle after certificate renewal.
if [[ ! -s "$tls_dir/employee.p12" || "$tls_dir/employee.crt" -nt "$tls_dir/employee.p12" ]]; then
    sudo -u "$SUDO_USER" bash -c '
        umask 077
        openssl pkcs12 -export -inkey "$1/employee.key" \
            -in "$1/employee.crt" -name "CrimeByteLab Employee" \
            -out "$1/employee.p12"
    ' bash "$tls_dir"
fi
printf 'Client HTTPS credentials prepared. Import %s and %s/employee.p12 in Firefox.\n' "$ca_file" "$tls_dir"
