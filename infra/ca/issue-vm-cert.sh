#!/bin/sh
# Usage: issue-vm-cert.sh <vm-name> <ip>...
# Issues the certificate of one VM, signed by the Infra CA, and packs the Java stores.
# Does nothing if the VM already has a certificate for the same addresses.
# Output: pki/vms/<vm-name>/{key.pem,cert.pem,keystore.p12,truststore.p12,keystore.env}
# For auth-server it also creates jwt-private.pem and jwt-public.pem, the keys of the access tokens.
# For key-vault it also creates kek.bin, the AES-256 key that wraps data keys.
# For case-manager-server it also creates hmac.key, the key of the HMAC stored with each evidence item.
# Needs OpenSSL 1.1.1 or newer and keytool (JDK).
set -eu

name=$1
shift
here="$(cd "$(dirname "$0")/../.." && pwd)/pki"
ca="$here/infra-ca"
dir="$here/vms/$name"

[ -f "$ca/cert.pem" ] || {
    echo "run ca-init.sh first" >&2
    exit 1
}

# Separate from the TLS key, and created only once. Before the certificate check below,
# so that it also happens for a VM that already has its certificate.
if [ "$name" = auth-server ] && [ ! -s "$dir/jwt-public.pem" ]; then
    (
        umask 077
        mkdir -p "$dir"
        openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$dir/jwt-private.pem" 2>/dev/null
        openssl pkey -in "$dir/jwt-private.pem" -pubout -out "$dir/jwt-public.pem"
    )
    echo "issued token signing key of $name"
fi

# key-encryption key of the Key Vault, also created only once: replacing it would make
# every data key wrapped so far unreadable
if [ "$name" = key-vault ] && [ ! -s "$dir/kek.bin" ]; then
    (
        umask 077
        mkdir -p "$dir"
        openssl rand -out "$dir/kek.bin" 32
    )
    echo "issued key-encryption key of $name"
fi

# key of the HMAC stored with each evidence item; created only once, since a new key would make
# the HMAC of every item stored so far fail
if [ "$name" = case-manager-server ] && [ ! -s "$dir/hmac.key" ]; then
    (
        umask 077
        mkdir -p "$dir"
        openssl rand -out "$dir/hmac.key" 32
    )
    echo "issued evidence HMAC key of $name"
fi

# the Case Manager and the Auth server check the signatures of the employees against the Employee CA
# (its public certificate)
if { [ "$name" = case-manager-server ] || [ "$name" = auth-server ]; } && [ -f "$here/employee-ca/cert.pem" ]; then
    mkdir -p "$dir"
    cp "$here/employee-ca/cert.pem" "$dir/employee-ca.pem"
fi

# the certificate is valid for the VM name, loopback and every address of the VM
san="DNS:$name,DNS:localhost,IP:127.0.0.1"
for ip in "$@"; do san="$san,IP:$ip"; done
# the name the employees use to reach the UI server
[ "$name" != employee-ui-server ] || san="$san,DNS:ui.crimebytelab.test"

if [ -f "$dir/cert.pem" ] && [ "$(cat "$dir/san.txt" 2>/dev/null)" = "$san" ]; then
    echo "unchanged $name"
    exit 0
fi

umask 077
mkdir -p "$dir"
openssl genrsa -out "$dir/key.pem" 3072 2>/dev/null
openssl req -new -key "$dir/key.pem" -subj "/O=CrimeByteLab/CN=$name" -out "$dir/csr.pem"

# one certificate per VM, used both as TLS server and as TLS client (mutual authentication)
printf '%s\n' \
    "basicConstraints=critical,CA:FALSE" \
    "keyUsage=critical,digitalSignature,keyEncipherment" \
    "extendedKeyUsage=serverAuth,clientAuth" \
    "subjectAltName=$san" \
    "subjectKeyIdentifier=hash" \
    "authorityKeyIdentifier=keyid" >"$dir/ext.cnf"
openssl x509 -req -in "$dir/csr.pem" -CA "$ca/cert.pem" -CAkey "$ca/key.pem" -CAcreateserial \
    -days 365 -sha256 -extfile "$dir/ext.cnf" -out "$dir/cert.pem" 2>/dev/null

# Java stores: keystore (own key + certificate) and truststore (Infra CA), same random password
pass=$(openssl rand -hex 16)
echo "KEYSTORE_PASSWORD=$pass" >"$dir/keystore.env"
openssl pkcs12 -export -inkey "$dir/key.pem" -in "$dir/cert.pem" -certfile "$ca/cert.pem" \
    -name "$name" -passout "pass:$pass" -out "$dir/keystore.p12"
rm -f "$dir/truststore.p12"
keytool -importcert -noprompt -alias infra-ca -file "$ca/cert.pem" \
    -keystore "$dir/truststore.p12" -storetype PKCS12 -storepass "$pass" >/dev/null

echo "$san" >"$dir/san.txt"
echo "issued $name"
