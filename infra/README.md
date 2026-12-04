# Deployment

Vagrant creates the VMs and assigns static addresses from [topology.yml](topology.yml).
[site.yml](site.yml) updates packages and installs dependencies. [inventory.ini](inventory.ini) lists the Vagrant VM names.

Run from the project root after starting the target VMs:

```sh
make deps
```

Each run gets the current SSH settings from Vagrant. Use `make deps VM=employee` to prepare only the Employee.

The Employee is the only VM with Xfce and Firefox. Open its console in virt-manager. If the graphical login has not started after installation, run `vagrant ssh employee -c 'sudo systemctl start lightdm'`.

## Manual network checks

| Where | Command | What it shows |
|---|---|---|
| Employee and Employee UI | `ip -br -4 addr` | Lists IPv4 addresses by interface. The `external` addresses are `10.10.10.10/24` and `10.10.10.11/24`, respectively. |
| Host | `vagrant ssh-config employee-ui-server` | Shows the SSH settings Vagrant uses for the UI. `HostName` is the address on the libvirt management network. |
| Employee | `ping -c 3 10.10.10.11` | Checks connectivity over `external` before the firewall is in place. The final policy should block ICMP Echo Requests on this interface while allowing WireGuard. |
| Employee and Employee UI | `wg --version` | Confirms the WireGuard command-line tool is installed. |
| Employee and Employee UI | `sudo sh -c 'umask 077; set -C; wg genkey > /etc/wireguard/private.key'` | Generates a private key on each VM with restricted permissions and preserves any existing key. |
| Employee and Employee UI | `sudo sh -c 'wg pubkey < /etc/wireguard/private.key'` | Prints the corresponding public key. Only the public key is shared with the other VM. |
| Employee and Employee UI | `sudo ip link add wg0 type wireguard` | Creates the temporary tunnel interface. Inspect its state with `ip -br link show wg0`. |
| Employee UI | `sudo ip addr add 10.10.90.1/24 dev wg0` | Assigns the site's tunnel address and connects the tunnel subnet on the UI. |
| Employee | `sudo ip addr add 10.10.90.2/32 dev wg0` | Assigns the client tunnel address. A separate route will select the UI address. |
| Employee and Employee UI | `ip -br -4 addr show dev wg0` | Checks the IPv4 address on the tunnel interface. |
| Employee UI | `sudo wg set wg0 private-key /etc/wireguard/private.key listen-port 51820` | Loads the UI's private key and sets the UDP listening port. |
| Employee | `sudo wg set wg0 private-key /etc/wireguard/private.key` | Loads the Employee's private key. WireGuard chooses the client's local UDP port. |
| Employee UI | `sudo wg set wg0 peer EMPLOYEE_PUBLIC_KEY allowed-ips 10.10.90.2/32` | Associates the Employee's public key with its tunnel address. |
| Employee | `sudo wg set wg0 peer UI_PUBLIC_KEY allowed-ips 10.10.90.1/32 endpoint 10.10.10.11:51820` | Associates the UI's public key with its tunnel address and sets the external UDP destination. |
| Employee and Employee UI | `sudo ip link set dev wg0 up` | Activates the WireGuard interface. |
| Employee | `sudo ip route add 10.10.90.1/32 dev wg0` | Sends only traffic for the UI's tunnel address through WireGuard. |
| Employee | `ip route get 10.10.90.1` | Checks that Linux selects `wg0` and the Employee's tunnel source address. |
| Employee | `ping -c 3 10.10.90.1` | Sends test traffic through the tunnel and triggers a WireGuard handshake. |
| Employee and Employee UI | `sudo wg show wg0` | Shows the peer, the latest handshake and the amount of data transferred. |

## Save the WireGuard configuration

On both VMs, save the running configuration to a restricted file:

```sh
sudo sh -c 'umask 077; set -C; wg showconf wg0 > /etc/wireguard/wg0.conf'
```

Edit `/etc/wireguard/wg0.conf` on each VM and add `Address = 10.10.90.1/24` under `[Interface]` on the Employee UI, or `Address = 10.10.90.2/32` on the Employee. The exported file contains the private key. Keep it on its own VM.

The certificate tools are in [ca/](ca). Database schemas and sample data are in [sql/](sql).
