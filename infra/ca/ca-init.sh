#!/bin/sh
# Creates the two CAs in pki/ at the repository root (git-ignored). Run on the host only:
# CA private keys never go to a VM, Ansible copies only each VM's own files.
#   infra-ca    signs the certificate of every VM (TLS servers and clients)
#   employee-ca signs the certificates of the employees (examiners and managers:
#               login and signatures)
# Needs OpenSSL 1.1.1 or newer.
set -eu

out="$(cd "$(dirname "$0")/../.." && pwd)/pki"
umask 077

for ca in infra employee; do
    dir="$out/$ca-ca"
    [ -f "$dir/cert.pem" ] && continue
    mkdir -p "$dir"
    openssl genrsa -out "$dir/key.pem" 3072 2>/dev/null
    openssl req -new -x509 -key "$dir/key.pem" -sha256 -days 1825 \
        -subj "/O=CrimeByteLab/CN=CrimeByteLab $ca CA" \
        -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
        -addext "keyUsage=critical,keyCertSign,cRLSign" \
        -addext "subjectKeyIdentifier=hash" \
        -out "$dir/cert.pem"
    echo "created $ca-ca"
done
