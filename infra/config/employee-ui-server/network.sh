#!/usr/bin/env bash
set -euo pipefail

if [[ $EUID -ne 0 ]]; then
    echo "Run this script with sudo." >&2
    exit 1
fi

# Keep Vagrant's addresses and management network; add only corporate routes.
ip -o -4 addr show dev eth2 | grep -q ' inet 10.10.20.11/24 '

# Replace makes repeated runs safe; routes last until the next reboot.
ip route replace 10.10.40.0/24 via 10.10.20.254
ip route replace 10.10.50.0/24 via 10.10.20.254
