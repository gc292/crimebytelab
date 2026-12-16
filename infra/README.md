# Deployment

Vagrant creates the VMs and assigns static addresses from [topology.yml](topology.yml).
[site.yml](site.yml) updates packages and installs dependencies. [inventory.ini](inventory.ini) lists the Vagrant VM names.

Run from the project root after starting the target VMs:

```sh
make deps
```

Each run gets the current SSH settings from Vagrant. Use `make deps VM=employee` to prepare only the Employee.

The Employee is the only VM with Xfce and Firefox. Open its console in virt-manager. If the graphical login has not started after installation, run `vagrant ssh employee -c 'sudo systemctl start lightdm'`.

## Firewall and routing

Configure routes and firewall rules manually or through per-machine scripts. The package playbook does not change firewall rules. Certificate distribution through Ansible is accepted. The database and Java-service playbooks also configure services; that use of Ansible remains under review. The existing UI firewall script is in `config/employee-ui-server/firewall.sh`. Corporate routes and application-interface firewall rules have been configured and tested with the Java services. The Internal Firewall also drops INPUT/OUTPUT on its three application interfaces; the management plane is separate.

## Corporate network scripts

The checked-in configuration reproduces the manual IPv4 forwarding policy: UI `10.10.20.11` may initiate TCP/443 connections to Auth `10.10.40.11` and Case Manager `10.10.50.12`, with established replies only. All other forwarding, including IPv6, is dropped. INPUT and OUTPUT are not hardened by this script; management and the firewall’s own INPUT/OUTPUT hardening are separate tasks.

Install packages first with `make deps VM=internal-firewall`. On fresh VMs, Vagrant mounts each machine's configuration at `/mnt/crimebytelab-config`. For VMs created before their configuration directories existed, run `vagrant reload <machine>` to create the mount; temporary routes and rules are lost on reboot until the scripts below have been applied.

Run inside each VM with sudo:

| VM | Command |
| --- | --- |
| Internal Firewall | `sudo bash /mnt/crimebytelab-config/firewall.sh` |
| Employee UI | `sudo bash /mnt/crimebytelab-config/network.sh` |
| Auth | `sudo bash /mnt/crimebytelab-config/network.sh` |
| Case Manager | `sudo bash /mnt/crimebytelab-config/network.sh` |

The firewall script also supports `--check` without applying changes. It installs the validated rule files in `/etc/iptables`, loads them with `iptables-restore` and enables `netfilter-persistent` for boot. These rules reproduce the manual setup tested on the Internal Firewall: TCP/443 reached both managers and TCP/22 was dropped. A refused TCP/443 connection confirms reachability, not a running HTTPS service.

Route scripts use the manually tested `ip route replace` commands. Run them after each boot; they do not install Netplan files. Use `vagrant reload <machine>` to reboot with shared-folder remounting; a plain guest reboot may leave `/mnt/crimebytelab-config` unmounted. The Internal Firewall script installs and applies `sysctl/60-crimebytelab-forwarding.conf`, matching the manually configured file, to persist IPv4 forwarding and keep IPv6 forwarding disabled. VM checks confirmed that filtering and forwarding settings survive reboot. Corporate routes disappear and were reapplied successfully with the route scripts. Afterwards, UI-to-manager TCP/443 reached both destinations (connection refused because no HTTPS service was listening), TCP/22 timed out and incremented the firewall DROP counter, and new manager-to-UI TCP/443 connections were blocked. These were the initial transport checks. The later Java workflow validation exercised the same paths with mTLS, signed requests and real PostgreSQL/Vault services; management isolation is still incomplete.

## Auth local firewall

The manually tested Auth rules are exported in `config/auth-server/iptables/`. On `eth1`, they accept only UI `10.10.20.11` to Auth `10.10.40.11:443` and established replies. Other input/output on that interface, IPv6 and forwarding are blocked. The management interface remains unrestricted pending separate hardening.

Install `iptables-persistent` (`make deps VM=auth-server` installs this dependency), then run `sudo bash /mnt/crimebytelab-config/firewall.sh` inside Auth. `--check` validates without applying. The script installs the exported files and enables boot loading. The Auth rules were confirmed after reboot: netfilter-persistent was active and the rules were unchanged. After manually reapplying its route, UI-to-Auth TCP/443 remained reachable; the earlier outbound test confirmed that Auth-initiated connections are dropped. The HTTPS service itself and management-interface restrictions remain unvalidated.

## Case Manager local firewall

The exported rules in `config/case-manager-server/iptables/` allow UI `10.10.20.11` to reach `10.10.50.12:443` and receive replies. The Case Manager may initiate TCP connections to Case DB `10.10.50.22:5432` and Key Vault `10.10.50.32:443`, accepting established replies only. Other application-interface traffic and forwarding, including IPv6, are blocked; management hardening remains pending.

Install `iptables-persistent` (`make deps VM=case-manager-server` includes it), then run `sudo bash /mnt/crimebytelab-config/firewall.sh`. The script supports `--check`, installs the exported rules and enables boot loading. UI reachability and blocking of Case Manager-initiated UI connections were manually checked. Reboot persistence was verified: IPv4/IPv6 rules remained loaded, netfilter-persistent was active and the script passed --check. After reapplying the route, UI-to-Case Manager TCP/443 remained reachable (connection refused without an HTTPS listener), while new Case Manager-to-UI TCP/443 connections timed out. The Case Manager-to-DB/Vault TCP paths were subsequently tested with temporary listeners; real PostgreSQL TLS and Java Vault mTLS were subsequently exercised by signed uploads/downloads through the Java applications.

## Case DB and Vault local firewalls

The configuration is in `config/case-manager-database/` and `config/key-vault/`. Both use `eth1` for the application network. Case DB accepts only Case Manager `10.10.50.12` on TCP/5432; Vault accepts only that caller on TCP/443. Replies are allowed, while other input/output on `eth1`, IPv6 on that interface and forwarding are dropped. Management on `eth0` is still unrestricted.

`make deps VM=case-manager-database` and `make deps VM=key-vault` include `iptables-persistent`. Inside each VM run `sudo bash /mnt/crimebytelab-config/firewall.sh`; use `--check` to validate first. Rules are installed in `/etc/iptables` and loaded by `netfilter-persistent` at boot.

Both scripts were applied twice without duplicate rules, and their IPv4/IPv6 rules and boot service were verified after `vagrant reload`. TCP connections from the Case Manager succeeded against temporary listeners; connections from a temporary unauthorized source address were dropped, as confirmed by INPUT counters. New DB/Vault connections to the Case Manager were dropped by OUTPUT rules. Temporary listeners and test-only source rules were removed afterwards. These initial checks validated network filtering. Subsequent Java CLI tests exercised the real PostgreSQL TLS and Vault mTLS paths; see the [validation record](../docs/NETWORK_CONSIDERATIONS.md#current-validation).

## Manual network checks

| Where                    | Command                                                                                   | What it shows                                                                                                                                                     |
| ------------------------ | ----------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Employee and Employee UI | `ip -br -4 addr`                                                                          | Lists IPv4 addresses by interface. The `external` addresses are `10.10.10.10/24` and `10.10.10.11/24`, respectively.                                              |
| Host                     | `vagrant ssh-config employee-ui-server`                                                   | Shows the SSH settings Vagrant uses for the UI. `HostName` is the address on the libvirt management network.                                                      |
| Employee                 | `ping -c 3 10.10.10.11`                                                                   | Checks connectivity over `external` before the firewall is in place. The final policy should block ICMP Echo Requests on this interface while allowing WireGuard. |
| Employee and Employee UI | `wg --version`                                                                            | Confirms the WireGuard command-line tool is installed.                                                                                                            |
| Employee and Employee UI | `sudo sh -c 'umask 077; set -C; wg genkey > /etc/wireguard/private.key'`                  | Generates a private key on each VM with restricted permissions and preserves any existing key.                                                                    |
| Employee and Employee UI | `sudo sh -c 'wg pubkey < /etc/wireguard/private.key'`                                     | Prints the corresponding public key. Only the public key is shared with the other VM.                                                                             |
| Employee and Employee UI | `sudo ip link add wg0 type wireguard`                                                     | Creates the temporary tunnel interface. Inspect its state with `ip -br link show wg0`.                                                                            |
| Employee UI              | `sudo ip addr add 10.10.90.1/24 dev wg0`                                                  | Assigns the site's tunnel address and connects the tunnel subnet on the UI.                                                                                       |
| Employee                 | `sudo ip addr add 10.10.90.2/32 dev wg0`                                                  | Assigns the client tunnel address. A separate route will select the UI address.                                                                                   |
| Employee and Employee UI | `ip -br -4 addr show dev wg0`                                                             | Checks the IPv4 address on the tunnel interface.                                                                                                                  |
| Employee UI              | `sudo wg set wg0 private-key /etc/wireguard/private.key listen-port 51820`                | Loads the UI's private key and sets the UDP listening port.                                                                                                       |
| Employee                 | `sudo wg set wg0 private-key /etc/wireguard/private.key`                                  | Loads the Employee's private key. WireGuard chooses the client's local UDP port.                                                                                  |
| Employee UI              | `sudo wg set wg0 peer EMPLOYEE_PUBLIC_KEY allowed-ips 10.10.90.2/32`                      | Associates the Employee's public key with its tunnel address.                                                                                                     |
| Employee                 | `sudo wg set wg0 peer UI_PUBLIC_KEY allowed-ips 10.10.90.1/32 endpoint 10.10.10.11:51820` | Associates the UI's public key with its tunnel address and sets the external UDP destination.                                                                     |
| Employee and Employee UI | `sudo ip link set dev wg0 up`                                                             | Activates the WireGuard interface.                                                                                                                                |
| Employee                 | `sudo ip route add 10.10.90.1/32 dev wg0`                                                 | Sends only traffic for the UI's tunnel address through WireGuard.                                                                                                 |
| Employee                 | `ip route get 10.10.90.1`                                                                 | Checks that Linux selects `wg0` and the Employee's tunnel source address.                                                                                         |
| Employee                 | `ping -c 3 10.10.90.1`                                                                    | Sends test traffic through the tunnel and triggers a WireGuard handshake.                                                                                         |
| Employee and Employee UI | `sudo wg show wg0`                                                                        | Shows the peer, the latest handshake and the amount of data transferred.                                                                                          |

## Save the WireGuard configuration

On both VMs, save the running configuration to a restricted file:

```sh
sudo sh -c 'umask 077; set -C; wg showconf wg0 > /etc/wireguard/wg0.conf'
```

Edit `/etc/wireguard/wg0.conf` on each VM and add `Address = 10.10.90.1/24` under `[Interface]` on the Employee UI, or `Address = 10.10.90.2/32` on the Employee. The exported file contains the private key. Keep it on its own VM.

## Signing certificates

`make pki` also issues, from the Employee CA, a signing certificate for the two test users (bob the manager and charlie the examiner), in `pki/employees/<user id>/`. The certificate's name is the user id of the Auth server's account, which is what the Case Manager compares with the token. `infra/ca/issue-employee-cert.sh <user id>` issues one for another user. The Case Manager and the Auth server get the Employee CA's public certificate (`employee-ca.pem`) with `make distribute-certs`; no server trusts that CA for TLS. The certificate is also used to log in: the Auth server checks a signature with it. `make pki` prints each certificate's serial number, which a manager gives to the CLI's `revoke-certificate` command. The Auth server keeps which accounts are disabled and which certificates are revoked in `/var/lib/crimebytelab/auth-state.json` (`AUTH_STATE_FILE`), created by `make servers`, so that a restart does not undo them.

## Databases

```sh
make pki         # on the host: CAs and every machine's certificate and key, in pki/
make deps        # packages
make databases   # roles, tables, triggers, grants and TLS on the database machine (the Case Manager's)
```

The database playbook has been applied to fresh VMs and again on top of an existing database. For each database machine it:

- creates the database, owned by `postgres`, and one application role (`case_manager`) that can only connect and use the grants in [sql/](sql);
- generates the role's password once on the host, in `pki/secrets/` (ignored by Git), and sets it over standard input;
- installs the machine's key and certificate from `pki/vms/<machine>/` and turns on TLS 1.3;
- listens only on the machine's own address and accepts, in `pg_hba.conf`, only that role, for that database only, from the Case Manager address in [topology.yml](topology.yml), over TLS with a password;
- applies the schema and the test data. Both are safe to repeat. The schema file also holds one-off upgrade statements for databases made earlier (for example dropping the old `audit_log.origin` column), written to be repeatable. The test data ([sql/case-manager-database/seed.sql](sql/case-manager-database/seed.sql)) creates the demonstration cases `CBL-TEST-001` and `CBL-TEST-002`, with placeholder keys, in every database it is applied to; a real deployment should not load it.

The certificate tools are in [ca/](ca). The Employee CA signs the certificates of the employees; the Infra CA signs those of the machines.

## Java service preparation

`make servers` runs [servers.yml](servers.yml). It needs `make distribute-certs` and `make databases` first: it stops unless the certificates were distributed and the database password exists, and it ends by checking that the database answers over TLS. It creates the service account and data directories, sets file permissions and writes `/etc/crimebytelab/service.env`. It does not deploy or start the Auth, Case Manager or Vault JARs: upload each to `/home/vagrant/<machine>.jar` (Setup step 6 in the [README](../README.md)), then run its `config/<machine>/deploy.sh`. The UI has a separate [HTTPS setup script](config/employee-ui-server/https.sh) and systemd unit.

The database name and application role are defined in [database-config.yml](database-config.yml); VM addresses stay in [topology.yml](topology.yml). The playbooks work and every deployment uses them, but configuring the database and the services through Ansible is still to be reviewed against the agreed package-only scope; certificate distribution is an accepted exception.

## HTTPS ports on VMs

All Java HTTPS services use TCP/443 on their respective VMs. The UI binds to `10.10.90.1`, Auth to `10.10.40.11`, Case Manager to `10.10.50.12` and Key Vault to `10.10.50.32`. Client URLs and the `PORT` setting use the same port.

The UI systemd unit already grants `CAP_NET_BIND_SERVICE`. When deploying Auth, Case Manager and Vault as non-root systemd services, grant that capability in their units too:

```ini
AmbientCapabilities=CAP_NET_BIND_SERVICE
CapabilityBoundingSet=CAP_NET_BIND_SERVICE
```

The units used for Auth, Case Manager and Vault validation are saved under each VM’s `config/<machine>/systemd/` directory. They load `/etc/crimebytelab/tls/keystore.env` and `/etc/crimebytelab/service.env`, run `/opt/crimebytelab/<machine>.jar` as the `crimebytelab` service user, and grant this capability. `make servers` only prepares settings; `deploy.sh` in each of these three directories installs the JAR (uploaded to `/home/vagrant/<machine>.jar`) and the unit, then enables and restarts the service. Run it inside the VM with `sudo bash /mnt/crimebytelab-config/deploy.sh` (`--check` validates the certificate, keys, settings and JAR without changing anything). The local test runner explicitly uses ports 9443–9446 on one host and needs no privileged-port capability.

## UI application firewall

`config/employee-ui-server/firewall.sh` validates `eth1` (`10.10.10.11`) and `eth2` (`10.10.20.11`), loads the saved IPv4/IPv6 rules and installs `sysctl/60-crimebytelab-forwarding.conf` to disable forwarding persistently. Only WireGuard UDP/51820 is allowed on the external interface. Inside `wg0`, only Employee `10.10.90.2` to UI `10.10.90.1:443` and established replies are accepted. On `eth2`, the UI can initiate TCP/443 only to Auth and Case Manager and receive their replies. Other input/output on these application interfaces is dropped; all forwarding is dropped. Management `eth0` remains unrestricted.

The rules and forwarding settings survived reboot; the Java UI service restarted successfully. The Employee Java CLI reached `/health`, while the no-certificate test was refused during the TLS handshake. Full Java flows and blocked-path tests are recorded in the [network matrix](../docs/NETWORK_CONSIDERATIONS.md#current-validation).

## Java validation on the current VMs

The installed Employee CLI wrapper can be run with `vagrant ssh employee -c crimebytelab-cli`. It loads that VM's test TLS stores from `~/java-tls` and personal test signing credentials from `~/signing-test`; these files are not tracked. Generated host credentials stay in `pki/`, and service environment files containing passwords stay on their VMs. The other Java services use the unit files described above, and the UI uses its existing HTTPS setup script and unit. This manual test deployment does not make the under-review service/database playbooks validated provisioning paths.

The full allowed-flow matrix, diagram and Java validation results are in [NETWORK_CONSIDERATIONS.md](../docs/NETWORK_CONSIDERATIONS.md). Management isolation remains open. The post-login issued-at timing issue was corrected in the Case Manager with a two-second tolerance limited to iat, and was regression-tested and checked on the VMs.
