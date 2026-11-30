#!/usr/bin/env bash
set -euo pipefail
config_dir=$(cd -- "$(dirname -- "$0")" && pwd)
test "$EUID" -eq 0
openssl verify -CAfile /etc/nginx/tls/infra-ca.crt -purpose sslserver \
    -verify_hostname ui.crimebytelab.test /etc/nginx/tls/ui.crt
key_public=$(openssl pkey -in /etc/nginx/tls/ui.key -pubout)
cert_public=$(openssl x509 -in /etc/nginx/tls/ui.crt -pubkey -noout)
test "$key_public" = "$cert_public"
test -s /var/www/crimebytelab/index.html
# Validate the candidate independently of the active nginx site.
candidate=$(mktemp)
trap 'rm -f "$candidate"' EXIT
{
    printf 'pid /run/nginx-config-check.pid;\nevents {}\nhttp {\n'
    cat "$config_dir/nginx/crimebytelab-test"
    printf '\n}\n'
} > "$candidate"
nginx -t -c "$candidate"
if [[ ${1:-} == "--check" ]]; then
    exit 0
fi
install -d -m 755 /etc/systemd/system/nginx.service.d
install -m 644 "$config_dir/nginx/crimebytelab-test" /etc/nginx/sites-available/crimebytelab-test
install -m 644 "$config_dir/systemd/nginx.service.d/override.conf" \
    /etc/systemd/system/nginx.service.d/override.conf
if [[ -L /etc/nginx/sites-enabled/default ]]; then
    unlink /etc/nginx/sites-enabled/default
fi
ln -sfn /etc/nginx/sites-available/crimebytelab-test /etc/nginx/sites-enabled/crimebytelab-test
chmod 600 /etc/nginx/tls/ui.key
nginx -t
systemctl daemon-reload
systemctl enable nginx
systemctl restart nginx
