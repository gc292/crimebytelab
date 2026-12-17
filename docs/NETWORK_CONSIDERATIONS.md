# CrimeByteLab Network Considerations

The communication matrix covers the application interfaces of the seven VMs.

## Topology

The seven VMs use four isolated application networks. Keep their static addresses in [infra/topology.yml](../infra/topology.yml).

| Network    | Subnet          | Connected VMs                                          |
| ---------- | --------------- | ------------------------------------------------------ |
| `external` | `10.10.10.0/24` | Employee and Employee UI                               |
| `ui`       | `10.10.20.0/24` | Employee UI and Internal Firewall                      |
| `auth`     | `10.10.40.0/24` | Internal Firewall and Auth Manager                     |
| `cases`    | `10.10.50.0/24` | Internal Firewall, Case Manager, Case DB and Key Vault |

Vagrant creates the VMs, attaches the interfaces and assigns the addresses. Ansible updates packages, installs dependencies and distributes certificates. Separate playbooks configure PostgreSQL and Java services. Configure routes and firewall rules separately. The Employee is the only VM with a graphical desktop.

## Traffic and service bindings

- **Employee access.** The Employee UI runs both WireGuard and the Java UI server. On `external`, the UI should accept only WireGuard at `10.10.10.11:51820/UDP`. The CLI reaches `https://ui.crimebytelab.test` at `10.10.90.1:443` through the tunnel. The server requires a client certificate. Traffic received over the tunnel must stay on the UI.
- **Internal application traffic.** The UI reaches Auth Manager and Case Manager through the Internal Firewall. The firewall policy permits the UI to reach only the service port (443/TCP) of the two managers. The Case Manager reaches its PostgreSQL server (5432/TCP) directly on its own segment, and its database configuration restricts access to that caller. Sessions and accounts are kept in memory by the Employee UI and the Auth Manager. The Case Manager reaches the Key Vault (443/TCP) on its segment, and the Key Vault accepts no other caller.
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
- **Management uses a separate network:** all VMs also have `eth0` on `192.168.121.0/24`. It is unrestricted and can bypass application-network policies. Internal Firewall INPUT/OUTPUT drops traffic on its three application interfaces; only the explicitly allowed FORWARD flows cross it. The matrix must not be interpreted as complete VM isolation.

## Diagram

[Open the SVG](../resources/network/topology.svg) or [PNG](../resources/network/topology.png). The [renderer](../resources/network/render.py) fixes the orthogonal layout; regenerate both with `python3 resources/network/render.py` (requires `rsvg-convert`, from `librsvg2-bin`). The [DOT file](../resources/network/topology.dot) retains the logical connectivity reference. Arrows show permitted request paths, including forwarding through the Internal Firewall; replies follow the reverse path.

![Application network topology](../resources/network/topology.svg)

## VM validation

Validated using the seven Vagrant/libvirt VMs.

The firewall rules were applied on the VMs, repeated without duplicate rules, and verified after reboot. Routes are deliberately reapplied with each VM's `network.sh`. WireGuard credentials are unchanged.

The Java applications run on separate VMs as non-root systemd services with `CAP_NET_BIND_SERVICE` for TCP/443. PostgreSQL 16 runs on the Case DB VM with TLS. Generated test PKI and role passwords remain under git-ignored `pki/`; CA private keys were not distributed. The Employee CLI uses its own stores and test-user signing credentials.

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
| New DB/Vault-to-Case Manager connections | Blocked by local firewall rules |
| Non-authorized source to DB/Vault service ports | Blocked, with destination INPUT counters confirming drops |

The Case Manager allows two seconds of issuer clock skew for `iat` only (`acceptIssuedAt(2)`). Expiry and `nbf` remain strict. Signature, issuer, audience and required claims are checked.

An issued-at time two seconds ahead returned 200. A ten-second offset, expired tokens, future `nbf`, wrong signatures, wrong issuers and wrong audiences returned 401. Five consecutive CLI login/list/logout cycles passed.

## Deployment, recovery and IPv6 validation

SHA-256 checks matched the four installed server JARs and CLI libraries to the Maven build. The database migration preserved cases, evidence and audit history without loading seed data or regenerating keys.

The recovery fixture is case `CBL-2026-0001`, evidence `96e991f6-eb93-4efa-a279-364958450598`: a 52-byte synthetic file with SHA-256 `92b8eec94da5c9dff3a812f8bcebb27339db489ed3c24de91a2a564cdb1f25ec`.

| Scenario | Observed result |
| --- | --- |
| Vault stopped with `systemctl stop` | Signed download returned HTTP 502; no destination file was saved. |
| PostgreSQL stopped | Case listing returned HTTP 500. |
| Either dependency started again | Signed download succeeded and matched the original bytes. |
| Case Manager, Vault, Auth and UI processes killed individually with SIGKILL | systemd started new processes. After each recovery, a fresh login and signed download succeeded. This does not imply existing sessions survive a restart. |
| Database and Internal Firewall VM reboots | PostgreSQL, saved IPv4/IPv6 rules and forwarding recovered; a subsequent signed download of the recovery fixture matched the original. |
| Consistent backup | With the four Java services stopped, `pg_dump -Fc` saved the database; archives saved encrypted evidence, server keys/settings, Employee credentials and PostgreSQL configuration/TLS keys. PostgreSQL globals and host PKI were also backed up. |
| Actual database restore | `pg_restore --clean --if-exists --exit-on-error` restored the application database. Counts and canonical row fingerprints matched for all eight tables before services restarted. |
| Actual evidence/key/configuration restore | Original server state and credential directories were moved aside and restored from archives. File hashes matched the backup, including encrypted evidence. Employee credentials and the PostgreSQL TLS key were also restored. |
| Application after restore | HTTPS readiness was checked before using the CLI; login, signed download, exact byte comparison, integrity check and audit-link check passed. systemd being active alone did not guarantee HTTPS readiness. |
| Host PKI archive | All 82 files matched after extraction into an isolated private directory; the live host PKI was not overwritten. |
| Audit validation | Recomputing each row hash with its corresponding format and checking predecessor links yielded zero mismatches. The CLI's `audit-log` itself checks predecessor links, not individual row hashes. |

Backups, deployment hashes and detailed test logs are retained outside the repository in a private local backup directory (directory mode 0700, archive/dump files 0600). CA private keys were not distributed. The restore exercised the existing PostgreSQL cluster and service identities. No keys were rotated. Temporary downloaded files and restore-check directories were removed.

### IPv6 traffic checks

Temporary ULA addresses and static neighbours were used so that blocked neighbour discovery could not mask the tested filter. A positive ICMPv6 echo control first proved each path worked with narrowly scoped temporary exceptions. Removing the relevant exception then caused a timeout and increased the expected DROP counter.

- INPUT and OUTPUT were exercised on all nine Ethernet application interfaces: UI external/UI, Internal Firewall UI/Auth/Cases, Auth, Case Manager, Case DB and Vault. The Employee's external interface supplied a test source; no Employee endpoint firewall is claimed.
- FORWARD was tested on a routed UI-to-Auth path. IPv6 forwarding was enabled temporarily to test the chain independently; the positive control passed, then removing FORWARD exceptions incremented its default-DROP counter.
- Original IPv6 rules, neighbours/routes and addresses were checked after cleanup; temporary rules/addresses were absent and Internal Firewall IPv6 forwarding was disabled again. The tunnel remains IPv4-only; these checks did not add IPv6 WireGuard peers or addresses.

## Authentication, sessions and upload boundaries

These checks used the installed Java build recorded above, with the routes reapplied after boot. All four server
JAR hashes matched the host artifacts. No firewall exceptions were added: temporary SSH TCP forwarding used
the Employee's VPN path to the UI and the UI's permitted path to Auth. Credentials stayed on the host/VMs; tokens
and cookies were kept only in the test process and were not printed.

| Scenario | Observed result |
| --- | --- |
| Auth `/challenge`, called from the UI network source with different valid Infra CA certificates | UI certificate: 200. Employee, Case Manager and Vault certificates: 403. This checks application identity, not just reachability or TLS trust. |
| Rotate an Auth refresh token, then reuse the original | First rotation: 200. Reused original: 401. Its successor also returned 401; a separate login still worked. |
| Auth logout, then try the same refresh token | 204, then 401. |
| UI session with temporary Auth `TOKEN_TTL=15` | A request before expiry and another after 17 seconds both returned 200; renewal was transparent. The UI login response exposed neither access nor refresh token. |
| UI logout, then reuse the old session cookie | 204, then 401. Cookie attributes included Secure, HttpOnly, SameSite=Strict and Path=/. |
| Default login limit, from one Employee address after a UI restart | Ten invalid attempts returned 401; the eleventh returned 429. After 61 seconds, an attempt returned 401 again instead of 429. No accounts were disabled. |
| Remove the Employee peer from the live WireGuard configuration | A fresh HTTPS connection failed. Restoring the saved live configuration restored a fresh HTTPS 200 response. The temporary root-only configuration copy was removed. |
| Upload with a temporary 1 MiB limit on UI and Case Manager | Empty, 1,048,575-byte and 1,048,576-byte files returned 201, each adding exactly one row/file and passing integrity checks. Empty files are permitted. |
| Upload of 1,048,577 bytes | HTTP 413 with an audit entry and no evidence row or stored file. Exceeding the total request limit also returned 413 without partial evidence. |
| Correctly signed upload with a deliberately wrong content hash | 400; no extra evidence row or stored file. |
| Two simultaneous 256 KiB uploads | Both returned 201; exactly two rows/files were added. Service memory peaks in this small run were about 121 MiB (UI) and 111 MiB (Case Manager), not a sustained-load or default-32-MiB benchmark. |

The synthetic upload fixture is case `CBL-2026-0002`. Accepted files and their audit records were retained as test
data. Temporary TTL and upload-limit overrides were removed and services restarted with their original defaults.

The unit tests cover refresh-token rotation, reuse, logout and absolute expiry; idle session
expiry exactly at 15 minutes; activity without extending the eight-hour absolute expiry; session-cookie invalidation;
refresh at five seconds remaining, refusal and concurrency; and rate limits per address and window boundary. Idle
and absolute expiry use controlled clocks.

No CRL/OCSP checking or equivalent transport-certificate revocation mechanism is configured in the application's
TLS setup. Personal signing-certificate revocation is separate and does not demonstrate revocation at the mTLS
handshake.

The Maven suite passed **41 tests**, including four tests for multipart size errors.

## Clean README installation

The Installation, Run and Employee CLI command blocks were executed in order on seven new Ubuntu 24.04 libvirt
VMs. No existing VM disks, application state, PKI, Vagrant metadata or build outputs
were copied. The application-network names were prefixed separately for isolation; VM addresses were unchanged.
The test reused the host toolchain, cached Vagrant box and Maven dependencies.

| Stage | Observed result |
| --- | --- |
| `vagrant up`, then `make deps` | Seven VMs created; package tasks completed with no failed/unreachable hosts. The initial package upgrade dominated setup time (`make deps`: about 28 minutes on this host). |
| `make pki`, `make employee-certs`, `make distribute-certs` | Independent Infra/Employee CAs created. Employee generated its own transport key on its VM. Certificate distribution completed without failures. |
| `make databases`, `make servers` | New PostgreSQL cluster/database, role, schema, seed data, service accounts and environment files configured successfully. |
| WireGuard peer generation, clean Maven build and server uploads | Passed; 41 unit tests passed. Installed hashes of all four server JARs matched the uploaded clean build. |
| README Run commands | Internal/endpoint firewalls, routes, VPN, services and Employee hostname configured successfully. All four Java services and PostgreSQL were active. |
| HTTPS connection checks | Health succeeded with the Employee certificate; TLS refused the connection without a client certificate. |
| CLI upload, signing-store transfer and interactive Java-store creation | Passed. Entering the store password at the CLI prompt and running `health` returned 200. |
| Application workflow from the Employee | Bob logged in, created a case and uploaded signed evidence. Charlie logged in but was refused access before assignment (403); after Bob's signed assignment, Charlie downloaded identical bytes and the integrity check passed. The audit log reported its chain intact. |

The fixture was case `CBL-2026-0001`, evidence `413ac658-756a-4878-81df-922777157111`, 51 bytes, SHA-256
`5ba4947a08346f7ff7269aa2c4defc3e5505916c1f49804aa40caeb096e83008` in the isolated test database.

The CLI workflow passed without Firefox. The LightDM start command in `infra/README.md` activated the desktop service.

## VirtualBox checks

Manual tests on seven VirtualBox VMs covered the following scenarios.

- **Disable and re-enable an account.** An open session of the disabled user got 401 on its next request, a new login was refused, a manager could not disable their own account (400), and after re-enabling the user logged in again.
- **Revoke a personal signing certificate.** After the revocation at Auth and at the Case Manager, the user's open session ended at once (401 for signed and unsigned requests, no file saved), a new login was refused, the refusal survived restarting Auth and the Case Manager, other users were not affected, and a reissued certificate worked.
- **Deploy from scratch.** All seven VMs were rebuilt twice with a script (certificates, databases, WireGuard, firewalls, services).
