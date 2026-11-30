#!/usr/bin/env bash
set -euo pipefail
test "$EUID" -eq 0
wg-quick strip wg0 >/dev/null
if [[ ${1:-} == "--check" ]]; then
    exit 0
fi
chmod 600 /etc/wireguard/wg0.conf
systemctl enable --now wg-quick@wg0
# Apply saved peer changes without dropping the tunnel.
wg syncconf wg0 <(wg-quick strip wg0)
