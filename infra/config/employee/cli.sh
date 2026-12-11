#!/usr/bin/env bash
# Opens the Employee CLI with its environment set. Run it as the desktop user (not as root).
#   cli.sh            open the CLI now
#   cli.sh --install  open it automatically on every interactive login (`vagrant ssh employee`), by adding a
#                     block to ~/.profile; exiting the CLI leaves you in the shell. Run once.
#   cli.sh --remove   take that block out again
# Needs the CLI in ~/employee-cli (see the README) and the certificates of `make employee-certs` in ~/tls.
# KEYSTORE_PASSWORD, if set, is used; otherwise the CLI asks for it.
set -euo pipefail

profile=$HOME/.profile
begin='# >>> crimebytelab employee cli >>>'
end='# <<< crimebytelab employee cli <<<'
script=$(cd -- "$(dirname -- "$0")" && pwd)/$(basename -- "$0")

drop_block() {
    [[ -f $profile ]] || return 0
    sed -i "/^$begin\$/,/^$end\$/d" "$profile"
}

case ${1:-} in
--install)
    drop_block # once only, however often it is run
    {
        echo "$begin"
        # only a person at a terminal: scripts and `vagrant ssh -c` are left alone
        echo "if [ -t 0 ] && [ -t 1 ] && [ -f '$script' ]; then bash '$script' || true; fi"
        echo "$end"
    } >>"$profile"
    echo "Installed: the CLI opens on every interactive login."
    exit 0
    ;;
--remove)
    drop_block
    echo "Removed."
    exit 0
    ;;
esac

if [[ $EUID -eq 0 ]]; then
    echo "Run this as the desktop user, not as root." >&2
    exit 1
fi
cli=$HOME/employee-cli/bin/employee-cli
[[ -f $cli ]] || {
    echo "The CLI is not in $HOME/employee-cli: see the README (vagrant upload apps/employee-cli/target/appassembler ...)." >&2
    exit 1
}

export TLS_DIR=${TLS_DIR:-$HOME/tls}
export SERVER_URL=${SERVER_URL:-https://ui.crimebytelab.test}
# the signing keys of the demonstration users, if they were copied here (SIGNING_P12 is used otherwise)
if [[ -z ${SIGNING_DIR:-} && -d $HOME/signing ]]; then
    export SIGNING_DIR=$HOME/signing
fi

# the Java stores, made once from the certificates of `make employee-certs`; the same password for both
if [[ ! -f $TLS_DIR/keystore.p12 || ! -f $TLS_DIR/truststore.p12 ]]; then
    if [[ -z ${KEYSTORE_PASSWORD:-} ]]; then
        read -r -s -p "Choose a password for the key stores (asked again by the CLI): " KEYSTORE_PASSWORD
        echo
        export KEYSTORE_PASSWORD
    fi
    openssl pkcs12 -export -inkey "$TLS_DIR/employee.key" -in "$TLS_DIR/employee.crt" \
        -passout env:KEYSTORE_PASSWORD -out "$TLS_DIR/keystore.p12"
    keytool -importcert -noprompt -alias infra-ca -file "$HOME/crimebytelab-infra-ca.crt" \
        -keystore "$TLS_DIR/truststore.p12" -storetype PKCS12 -storepass:env KEYSTORE_PASSWORD >/dev/null
    chmod 600 "$TLS_DIR/keystore.p12"
fi

exec sh "$cli"
