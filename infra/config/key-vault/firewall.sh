#!/usr/bin/env bash
set -euo pipefail

config_dir=$(cd -- "$(dirname -- "$0")" && pwd)
if [[ $EUID -ne 0 ]]; then
    echo "Run this script with sudo." >&2
    exit 1
fi

# Validate the application interface and the application rules before applying them.
ip -o -4 addr show dev eth1 | grep -q ' inet 10.10.50.32/24 '
iptables-restore --test <"$config_dir/iptables/rules.v4"
ip6tables-restore --test <"$config_dir/iptables/rules.v6"

systemctl cat netfilter-persistent.service >/dev/null

if [[ ${1:-} == "--check" ]]; then
    exit 0
fi

# Install the validated rules and load them now and at boot.
install -d -m 755 /etc/iptables
install -m 644 "$config_dir/iptables/rules.v4" /etc/iptables/rules.v4
install -m 644 "$config_dir/iptables/rules.v6" /etc/iptables/rules.v6
iptables-restore </etc/iptables/rules.v4
ip6tables-restore </etc/iptables/rules.v6
systemctl enable netfilter-persistent
