# Deployment

Vagrant creates the VMs and assigns static addresses from [topology.yml](topology.yml).
[site.yml](site.yml) updates packages and installs dependencies. [inventory.ini](inventory.ini) lists the Vagrant VM names.

Run from the project root after starting the target VMs:

```sh
make deps
```

Each run gets the current SSH settings from Vagrant. Use `make deps VM=employee` to prepare only the Employee.

The Employee is the only VM with Xfce and Firefox. Open its console in virt-manager. If the graphical login has not started after installation, run `vagrant ssh employee -c 'sudo systemctl start lightdm'`.

## Firewall (default deny)

Every VM drops all traffic by default, in both directions, and allows only the `flows` listed in [topology.yml](topology.yml). The internal firewall also drops, by default, everything it forwards.

```sh
make deps       # packages first
make firewall   # routes, IP forwarding on the internal firewall, and the nftables rules
make verify     # with all VMs up: allowed flows are not blocked, everything else is
```

- Each machine gets rules for its own flows only: what it receives, what it sends and, on the internal firewall, what it forwards. A flow between two networks must be allowed on the sender, on the internal firewall and on the receiver.
- Always allowed: loopback, replies to connections the machine started, SSH in from the host's address only (the default gateway) on the hypervisor's management interface, and DHCP on that interface so the lease renews. Nothing else, ICMP echo included.
- `make deps` opens the firewall only while it installs packages, and applies the saved rules again in the same run.
- Ports: 443 for the nginx of the UI server, 8443 for the Auth and Case Manager Java servers (the UI server calls them directly, as in its README), 5432 for PostgreSQL, 51820/UDP for WireGuard. Change them in the `flows`.
- To add a flow, add a line to `flows` and run `make firewall`.
- `make verify` needs no service to be running. A closed port that answers "refused" proves the packet got through; a drop shows as a timeout.
- The UI's earlier iptables rules (`config/employee-ui-server/firewall.sh`) are superseded by these. Do not run both.
- Not covered yet: the mock evidence database (it is not a VM yet) and the traffic inside the WireGuard tunnel beyond HTTPS to the UI.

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

## Signing certificates

`make pki` also issues, from the Employee CA, a signing certificate for the two test users (bob the manager and charlie the examiner), in `pki/employees/<user id>/`. The certificate's name is the user id of the Auth server's account, which is what the Case Manager compares with the token. `infra/ca/issue-employee-cert.sh <user id>` issues one for another user. The Case Manager and the Auth server get the Employee CA's public certificate (`employee-ca.pem`) with `make distribute-certs`; no server trusts that CA for TLS. The certificate is also used to log in: the Auth server checks a signature with it. `make pki` prints each certificate's serial number, which a manager gives to the CLI's `revoke-certificate` command. The Auth server keeps which accounts are disabled and which certificates are revoked in `/var/lib/crimebytelab/auth-state.json` (`AUTH_STATE_FILE`), created by `make servers`, so that a restart does not undo them.

## Databases (draft)

```sh
make pki         # on the host: CAs and every machine's certificate and key, in pki/
make deps        # packages
make databases   # roles, tables, triggers, grants and TLS on the database machine (the Case Manager's)
```

[databases.yml](databases.yml) has never run on the VMs. For each database machine it:

- creates the database, owned by `postgres`, and one application role (`case_manager`) that can only connect and use the grants in [sql/](sql);
- generates the role's password once on the host, in `pki/secrets/` (ignored by Git), and sets it over standard input;
- installs the machine's key and certificate from `pki/vms/<machine>/` and turns on TLS 1.3;
- listens only on the machine's own address and accepts, in `pg_hba.conf`, only that role, from the one machine named in the `flows` of [topology.yml](topology.yml), over TLS with a password;
- applies the schema and the test data. Both are safe to repeat.

The certificate tools are in [ca/](ca). The Employee CA signs the certificates of the employees; the Infra CA signs those of the machines.
