#!/usr/bin/env bash
set -euo pipefail

config_dir=$(cd -- "$(dirname -- "$0")" && pwd)
if [[ $EUID -ne 0 ]]; then
    echo "Run this script with sudo." >&2
    exit 1
fi

tls_dir=/etc/crimebytelab/tls
jar=/home/vagrant/employee-ui-server.jar
openssl verify -CAfile "$tls_dir/infra-ca.pem" -purpose sslserver \
    -verify_hostname ui.crimebytelab.test "$tls_dir/cert.pem"
for file in keystore.p12 truststore.p12 keystore.env; do
    test -s "$tls_dir/$file"
done
test -s "$jar"

if [[ ${1:-} == "--check" ]]; then
    exit 0
fi

# nginx from an earlier setup would still hold port 443
if systemctl cat nginx.service >/dev/null 2>&1; then
    systemctl disable --now nginx
fi
install -D -m 644 "$jar" /opt/crimebytelab/employee-ui-server.jar
install -m 644 "$config_dir/systemd/employee-ui-server.service" /etc/systemd/system/
systemctl daemon-reload
systemctl enable employee-ui-server
systemctl restart employee-ui-server
