#!/bin/sh
# Usage: issue-employee-cert.sh <user-id>
# Issues the signing certificate of one employee, signed by the Employee CA. The certificate's CN is
# the user id, the `sub` of that user's access tokens, so the Case Manager can tell whose signature it is.
# It is only for signatures (key usage digitalSignature), never for TLS: the Employee CA is not trusted
# by any server's TLS.
# Output: pki/employees/<user-id>/{key.pem,cert.pem,signing.p12,signing.env}. Created once.
# The host makes the key, as for the machines; the user's workstation needs signing.p12 and its password.
# Needs OpenSSL 1.1.1 or newer.
set -eu

id=$1
case $id in
[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]-*-*-*-*) ;;
*)
    echo "the user id must be a UUID, in lower case" >&2
    exit 1
    ;;
esac
here="$(cd "$(dirname "$0")/../.." && pwd)/pki"
ca="$here/employee-ca"
dir="$here/employees/$id"

[ -f "$ca/cert.pem" ] || {
    echo "run ca-init.sh first" >&2
    exit 1
}
serial() { openssl x509 -in "$dir/cert.pem" -noout -serial | cut -d= -f2 | tr 'A-F' 'a-f' | sed 's/^0*//'; }
if [ -f "$dir/cert.pem" ]; then
    echo "unchanged $id, certificate serial $(serial)"
    exit 0
fi

umask 077
mkdir -p "$dir"
openssl genrsa -out "$dir/key.pem" 3072 2>/dev/null
openssl req -new -key "$dir/key.pem" -subj "/O=CrimeByteLab/CN=$id" -out "$dir/csr.pem"
printf '%s\n' \
    "basicConstraints=critical,CA:FALSE" \
    "keyUsage=critical,digitalSignature" \
    "subjectKeyIdentifier=hash" \
    "authorityKeyIdentifier=keyid" >"$dir/ext.cnf"
openssl x509 -req -in "$dir/csr.pem" -CA "$ca/cert.pem" -CAkey "$ca/key.pem" -CAcreateserial \
    -days 365 -sha256 -extfile "$dir/ext.cnf" -out "$dir/cert.pem" 2>/dev/null

pass=$(openssl rand -hex 16)
echo "SIGNING_PASSWORD=$pass" >"$dir/signing.env"
openssl pkcs12 -export -inkey "$dir/key.pem" -in "$dir/cert.pem" -certfile "$ca/cert.pem" \
    -name "$id" -passout "pass:$pass" -out "$dir/signing.p12"
echo "issued $id, certificate serial $(serial)  (what a manager gives to revoke-certificate)"
