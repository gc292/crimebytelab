#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "$0")/../.."
ca_dir=${1:-"$PWD/pki/infra-ca"}
umask 077
mkdir -p "$ca_dir"
chmod 700 "$ca_dir"
ca_dir=$(cd "$ca_dir" && pwd)

# Keep the CA key on the host. OpenSSL prompts for its passphrase.
if [[ ! -s "$ca_dir/key.pem" && ! -e "$ca_dir/cert.pem" ]]; then
    openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 \
        -aes-256-cbc -out "$ca_dir/key.pem"
fi
if [[ ! -s "$ca_dir/cert.pem" ]]; then
    openssl req -new -x509 -key "$ca_dir/key.pem" -sha256 -days 365 \
        -subj "/O=CrimeByteLab/CN=CrimeByteLab Infra CA" \
        -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
        -addext "keyUsage=critical,keyCertSign,cRLSign" \
        -out "$ca_dir/cert.pem"
fi
openssl verify -CAfile "$ca_dir/cert.pem" "$ca_dir/cert.pem"
ca_public=$(openssl x509 -in "$ca_dir/cert.pem" -pubkey -noout)
key_public=$(openssl pkey -in "$ca_dir/key.pem" -pubout)
test "$ca_public" = "$key_public"

# Generate the Employee key and CSR on its VM.
machine=employee
vagrant ssh "$machine" -c "sudo bash -s -- '$machine'" <<'REMOTE'
set -euo pipefail
umask 077
install -d -m 700 /etc/crimebytelab/tls
if [[ ! -s /etc/crimebytelab/tls/private.key ]]; then
    existing=/home/vagrant/tls/employee.key
    if [[ -s $existing ]]; then
        install -m 600 "$existing" /etc/crimebytelab/tls/private.key
    else
        openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
            -out /etc/crimebytelab/tls/private.key
    fi
fi
openssl req -new -key /etc/crimebytelab/tls/private.key \
    -subj "/O=CrimeByteLab/CN=$(hostname)" \
    -out /home/vagrant/crimebytelab.csr
chmod 644 /home/vagrant/crimebytelab.csr
REMOTE

# Sign the public CSR on the host. The private key stays on the VM.
vagrant ssh "$machine" -c 'cat /home/vagrant/crimebytelab.csr' >"$ca_dir/$machine.csr"
openssl req -in "$ca_dir/$machine.csr" -noout -verify
openssl x509 -req -in "$ca_dir/$machine.csr" \
    -CA "$ca_dir/cert.pem" -CAkey "$ca_dir/key.pem" \
    -set_serial "0x$(openssl rand -hex 16)" \
    -days 90 -sha256 -extfile infra/config/employee/tls/employee.ext \
    -out "$ca_dir/$machine.crt"

# Copy the public certificates back and install the client credentials.
vagrant upload "$ca_dir/$machine.crt" /home/vagrant/crimebytelab.crt "$machine"
vagrant upload "$ca_dir/cert.pem" /home/vagrant/crimebytelab-infra-ca.crt "$machine"
vagrant ssh "$machine" -c "sudo bash -s -- '$machine'" <<'REMOTE'
set -euo pipefail
install -d -m 700 -o vagrant -g vagrant /home/vagrant/tls
install -m 600 -o vagrant -g vagrant /etc/crimebytelab/tls/private.key /home/vagrant/tls/employee.key
install -m 644 -o vagrant -g vagrant /home/vagrant/crimebytelab.crt /home/vagrant/tls/employee.crt
REMOTE
