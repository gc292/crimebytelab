# CrimeByteLab Network Considerations

Use these network constraints when implementing or deploying a service for the first lab milestone.

## Topology

The seven VMs use four isolated application networks. Keep their static addresses in [infra/topology.yml](../infra/topology.yml).

| Network    | Subnet          | Connected VMs                                          |
| ---------- | --------------- | ------------------------------------------------------ |
| `external` | `10.10.10.0/24` | Employee and Employee UI                               |
| `ui`       | `10.10.20.0/24` | Employee UI and Internal Firewall                      |
| `auth`     | `10.10.40.0/24` | Internal Firewall and Auth Manager                     |
| `cases`    | `10.10.50.0/24` | Internal Firewall, Case Manager, Case DB and Key Vault |

Vagrant creates the VMs, attaches the interfaces and assigns the addresses. Ansible updates packages, installs dependencies and distributes certificates. The additional database and service configuration playbooks are under review against the agreed scope. Configure routes and firewall rules separately. The Employee is the only VM with a graphical desktop.

## Traffic and service bindings

- **Employee access.** The Employee UI runs both WireGuard and the Java UI server. On `external`, the UI should accept only WireGuard at `10.10.10.11:51820/UDP`. The CLI reaches `https://ui.crimebytelab.test` at `10.10.90.1:443` through the tunnel. The server requires a client certificate. Traffic received over the tunnel must stay on the UI.
- **Internal application traffic.** The UI reaches Auth Manager and Case Manager through the Internal Firewall. The intended firewall policy permits the UI to reach only the service port (443/TCP) of the two managers. The Case Manager reaches its PostgreSQL server (5432/TCP) directly on its own segment, and its draft database configuration restricts access to that caller. Sessions and accounts are kept in memory by the Employee UI and the Auth Manager. The Case Manager reaches the Key Vault (443/TCP) on its segment, and the Key Vault accepts no other caller.
- **Management.** Use the hypervisor's separate network for Vagrant and Ansible SSH. Restrict management SSH to the host. Validate that the Employee cannot use that network to reach the UI or bypass the application network rules.

Use TLS between machines and give each VM that terminates TLS its own certificate. The WireGuard keys and client mTLS credentials are separate. Links between the applications use mutual TLS; the connection to PostgreSQL uses TLS with a password. The applications listen on loopback unless `BIND` is set to the VM address.

## Communication matrix

The matrix describes **new application connections over the application interfaces**, not replies, loopback or the management network. `BLOCK` means that no such application connection is allowed. Established replies for allowed flows follow the reverse path. WireGuard's outer UDP transport is listed separately below.

| Initiator → destination | Employee | UI | Auth | Case Manager | Case DB | Key Vault |
| --- | --- | --- | --- | --- | --- | --- |
| Employee | — | TCP/443 via VPN only | BLOCK | BLOCK | BLOCK | BLOCK |
| UI | BLOCK | — | TCP/443 | TCP/443 | BLOCK | BLOCK |
| Auth | BLOCK | BLOCK | — | BLOCK | BLOCK | BLOCK |
| Case Manager | BLOCK | BLOCK | BLOCK | — | TCP/5432 | TCP/443 |
| Case DB | BLOCK | BLOCK | BLOCK | BLOCK | — | BLOCK |
| Key Vault | BLOCK | BLOCK | BLOCK | BLOCK | BLOCK | — |

### Allowed-flow register

| ID | Initiator | Destination | Transport | Protection | Enforcement |
| --- | --- | --- | --- | --- | --- |
| VPN-01 | Enrolled WireGuard peer; lab endpoint `10.10.10.10` | UI external `10.10.10.11:51820` | UDP | WireGuard peer keys | UI `eth1` INPUT/OUTPUT. The client's UDP port is dynamic; UI uses source port 51820. |
| APP-01 | Employee tunnel `10.10.90.2` | UI tunnel `10.10.90.1:443` | TCP | Java mTLS; login/session for application operations | UI `wg0` INPUT/OUTPUT |
| APP-02 | UI `10.10.20.11` | Auth `10.10.40.11:443` | TCP | Java mTLS; Auth checks the UI identity | UI, Internal Firewall and Auth |
| APP-03 | UI `10.10.20.11` | Case Manager `10.10.50.12:443` | TCP | Java mTLS; Case Manager checks the UI identity, JWT and operation permissions | UI, Internal Firewall and Case Manager |
| DATA-01 | Case Manager `10.10.50.12` | Case DB `10.10.50.22:5432` | TCP | PostgreSQL TLS, verified server certificate and SCRAM password | Case Manager and Case DB local firewalls; `pg_hba.conf` |
| KEY-01 | Case Manager `10.10.50.12` | Key Vault `10.10.50.32:443` | TCP | Java mTLS; Vault checks the Case Manager identity | Case Manager and Vault local firewalls |

The Internal Firewall routes APP-02 and APP-03 without terminating TLS. DATA-01 and KEY-01 stay on the Cases subnet, so their local firewalls enforce them. There is no Corporate DB, Session DB or separate Evidence Manager VM in this topology; encrypted evidence files are stored on the Case Manager.

### Blocked paths and limits

- External access to UI TCP/443 or SSH is blocked; only UDP/51820 is exposed on its external interface.
- Inside the tunnel only Employee-to-UI TCP/443 is accepted. SSH, HTTP and direct VPN transit to Auth, Case Manager, DB and Vault are blocked.
- The UI application makes its own outbound connections to managers. UI IPv4/IPv6 forwarding is disabled and FORWARD defaults to DROP.
- UI-to-DB/Vault, Auth-to-Cases, manager-initiated UI connections, DB/Vault-initiated application connections and other unlisted application traffic are blocked.
- IPv6 traffic on the server application interfaces and IPv6 forwarding are blocked; IPv4 loopback remains available.
- **Management is a separate, unfinished plane:** all VMs also have `eth0` on `192.168.121.0/24`. It is still unrestricted and can bypass application-network policies. Internal Firewall INPUT/OUTPUT hardening also remains pending. The matrix must not be interpreted as complete VM isolation.

## Diagram

[Open the SVG](../resources/network/topology.svg), [PNG](../resources/network/topology.png) or editable [Graphviz source](../resources/network/topology.dot). The arrows show allowed initiations; responses are implicit. Regenerate with `dot -Tsvg resources/network/topology.dot -o resources/network/topology.svg` (Graphviz).

![Application network topology](../resources/network/topology.svg)

## Current validation

Validated on 2026-12-08 against the current worktree, using the seven Vagrant/libvirt VMs.

The firewall rules were applied on the VMs, repeated without duplicate rules, and verified after reboot. Routes are deliberately reapplied with each VM's `network.sh`. WireGuard credentials are unchanged.

The Java applications were built from the current worktree and installed on separate VMs as non-root systemd services with `CAP_NET_BIND_SERVICE` for TCP/443. The old nginx UI was disabled; the UI now runs the repository's Java service. PostgreSQL 16 runs on the Case DB VM with TLS. Generated test PKI and role passwords remain under git-ignored `pki/`; CA private keys were not distributed. The Employee CLI uses its own stores and test-user signing credentials.

Validated through the Employee VM and WireGuard:

| Check | Observed result |
| --- | --- |
| Java UI `/health` with the Employee certificate | HTTP 200 |
| Java UI without a client certificate | TLS `certificate_required` refusal |
| Login using password and personal signature | HTTP 200 |
| Create case and upload signed evidence | HTTP 201; exercised the real Java Auth, Case Manager, Vault and PostgreSQL services |
| Signed evidence download and integrity check | HTTP 200; downloaded bytes matched the original; integrity check returned true |
| Examiner without assignment | Access refused; no downloaded file |
| Examiner after assignment | Download succeeded and bytes matched |
| Employee-to-UI SSH inside VPN / HTTPS on the external IP | Timed out |
| UI-to-manager TCP/22 and direct UI-to-DB/Vault | Timed out |
| Employee widens its own VPN routes towards corporate services | All four direct access attempts timed out; temporary client changes were reverted |
| New DB/Vault-to-Case Manager connections | Blocked in earlier local firewall tests |
| Non-authorized source to DB/Vault service ports | Blocked, with destination INPUT counters confirming drops |

The intermittent immediate post-login `401` was reproduced: the same correctly signed JWT returned 401 before its `iat` and 200 after that instant; the Case Manager log identified the issued-at check. A regression test with a fixed clock also failed on the old policy when the issuer was one second ahead. The Case Manager now accepts at most two seconds of issuer clock skew for `iat` only (`acceptIssuedAt(2)`); expiry and `nbf` remain strict. Signature, issuer, audience and required-claim checks remain enabled.

Six regression tests and the full Maven build passed. On the VMs, an issued-at two seconds ahead returned 200; an issued-at ten seconds ahead, expired tokens, future `nbf`, wrong signatures, wrong issuers and wrong audiences returned 401. Five immediate Java CLI login/list/logout cycles passed after deploying the corrected JAR. The temporary debug override and token-header file were removed. Clocks still need to remain synchronised: larger drift is intentionally rejected. These checks do not constitute a full authentication stress test or security assessment.

## Remaining validation

The main workflow is validated. Since the record above, these scenarios were also checked by hand on the VMs (9 to 10 December, VirtualBox, VMs rebuilt from scratch); the negative network tests of the record above were not repeated:

- **Disable and re-enable an account.** An open session of the disabled user got 401 on its next request, a new login was refused, a manager could not disable their own account (400), and after re-enabling the user logged in again.
- **Revoke a personal signing certificate.** After the revocation at Auth and at the Case Manager, the user's open session ended at once (401 for signed and unsigned requests, no file saved), a new login was refused, the refusal survived restarting Auth and the Case Manager, other users were not affected, and a reissued certificate worked.
- **Deploy from scratch.** All seven VMs were rebuilt twice with a script (certificates, databases, WireGuard, firewalls, services).

Still open:

- Operational revocation of mTLS certificates and WireGuard peers (only personal signing certificates were revoked).
- Refresh-token rotation and reuse, and the full session-expiry lifecycle.
- Recover from service failures and restore persistent data and keys without losing access to encrypted evidence. Only restarting Auth and the Case Manager was tried.
- Follow the README by hand on clean VMs or another host, including PKI distribution, database setup and service environment files.
- Complete and test management-plane and Internal Firewall control-plane restrictions; SSH is deliberately deferred for this phase.

The local integration script and unit tests provide additional coverage, but they must not be presented as validation of all these scenarios on the seven-VM network.
