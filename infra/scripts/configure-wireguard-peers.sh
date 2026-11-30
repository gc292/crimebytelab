#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/../.."

read_public_key() {
    vagrant ssh "$1" -c 'sudo bash -s' <<'REMOTE'
set -euo pipefail
install -d -m 700 /etc/wireguard
umask 077
if [[ ! -s /etc/wireguard/private.key ]]; then
    wg genkey > /etc/wireguard/private.key
fi
wg pubkey < /etc/wireguard/private.key
REMOTE
}

employee_key=$(read_public_key employee)
ui_key=$(read_public_key employee-ui-server)
for key in "$employee_key" "$ui_key"; do
    if [[ ! $key =~ ^[A-Za-z0-9+/]{43}=$ ]]; then
        printf 'Could not read a WireGuard public key from each VM.\n' >&2
        exit 1
    fi
done

configure_vm() {
    local machine=$1 peer_key=$2 address=$3 peer_address=$4
    vagrant ssh "$machine" -c "sudo bash -s -- '$peer_key' '$address' '$peer_address' '$machine'" <<'REMOTE'
set -euo pipefail
umask 077
temporary_dir=$(mktemp -d /etc/wireguard/peer-setup.XXXXXX)
temporary="$temporary_dir/wg0.conf"
trap 'rm -f "$temporary"; rmdir "$temporary_dir"' EXIT
{
    printf '[Interface]\nAddress = %s\nPrivateKey = ' "$2"
    cat /etc/wireguard/private.key
    if [[ $4 == employee-ui-server ]]; then
        printf '\nListenPort = 51820\n'
    fi
    printf '\n[Peer]\nPublicKey = %s\nAllowedIPs = %s\n' "$1" "$3"
    if [[ $4 == employee ]]; then
        printf 'Endpoint = 10.10.10.11:51820\n'
    fi
} > "$temporary"
wg-quick strip "$temporary" >/dev/null
if [[ -f /etc/wireguard/wg0.conf && ! -e /etc/wireguard/wg0.conf.before-peer-setup ]]; then
    cp -p /etc/wireguard/wg0.conf /etc/wireguard/wg0.conf.before-peer-setup
fi
mv -f "$temporary" /etc/wireguard/wg0.conf
printf '%s: saved /etc/wireguard/wg0.conf\n' "$4"
REMOTE
}

configure_vm employee-ui-server "$employee_key" 10.10.90.1/24 10.10.90.2/32
configure_vm employee "$ui_key" 10.10.90.2/32 10.10.90.1/32
printf 'Configuration saved on both VMs. Restart wg-quick@wg0 on each VM to apply it.\n'
