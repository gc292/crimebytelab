#!/usr/bin/env bash
set -euo pipefail

config_dir=$(cd -- "$(dirname -- "$0")" && pwd)
if [[ $EUID -ne 0 ]]; then
    echo "Run this script with sudo." >&2
    exit 1
fi

service=case-manager-server
tls_dir=/etc/crimebytelab/tls
jar=/home/vagrant/$service.jar
# make distribute-certs and make servers come first: certificate, keys, service user and settings
openssl verify -CAfile "$tls_dir/infra-ca.pem" -purpose sslserver "$tls_dir/cert.pem"
for file in "$tls_dir/keystore.p12" "$tls_dir/truststore.p12" "$tls_dir/keystore.env" \
    "$tls_dir/jwt-public.pem" "$tls_dir/hmac.key" "$tls_dir/employee-ca.pem" \
    /etc/crimebytelab/service.env "$jar"; do
    test -s "$file" || {
        echo "Missing or empty: $file" >&2
        exit 1
    }
done
id crimebytelab >/dev/null
test -d /var/lib/crimebytelab/evidence

if [[ ${1:-} == "--check" ]]; then
    exit 0
fi

install -D -m 644 "$jar" "/opt/crimebytelab/$service.jar"
install -m 644 "$config_dir/systemd/$service.service" /etc/systemd/system/
systemctl daemon-reload
systemctl enable "$service"
systemctl restart "$service"
