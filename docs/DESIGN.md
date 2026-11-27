# Design decisions: applications and databases

Draft, 2026-11-27. Scope: Auth Manager, Case Manager, their databases, the UI server session, and the network, firewall and TLS around them.
Out of scope for now: the custom cryptographic protocol, the Evidence Manager, the forensic network.
Feeds [REPORT.md](../REPORT.md) sections 1.4, 1.5 and 2.

Status: **Decided** = agreed in discussion. **Proposed** = suggested, nobody objected. **Open** = needs a decision (section 10).

## 1. Context

CrimeByteLab keeps digital evidence for case files and must keep it confidential, intact and accessible only to authorised users.
It must also be possible to say who accessed each item, what they did and in which context, and to prove who validated a result.
Threats named in the scenario: outside attackers, an authorised user exceeding privileges, impersonation, tampered results.

## 2. Machines and networks

| Decision | Status |
|---|---|
| One VM per application, built with Vagrant (VirtualBox) and Ansible. No Docker phase. | Decided |
| Network layout is the one in `infra/topology.yml`: five internal /24 networks, databases on their own `internal-data` segment, `internal-firewall` routes between `perimeter` and `internal-servers`. | Decided |
| Each VM has a role: `app` (nginx + Java service), `database` (PostgreSQL) or `router` (the gateway, next row). | Decided |
| The Employee UI network and the corporate network are joined **only** through `internal-firewall`, a dedicated VM that routes and filters and runs no application. It does not terminate TLS and does not NAT, so TLS between the UI server and the back ends passes through it untouched and the back ends see the UI server's real address. | Decided |
| The employee never calls Auth Manager or Case Manager directly. It talks to `employee-ui-server`, which calls them through `internal-firewall`. | Decided (existing topology) |
| Backend language: Java, with Javalin (already used by the repo). | Decided |

## 3. Firewall

| Decision | Status |
|---|---|
| nftables on every VM, default **drop** on input, forward and output. | Decided |
| Only the flows declared in `topology.yml` are allowed, in both directions: each machine filters what it receives and what it sends. | Decided |
| Databases have no outgoing flow, so they cannot start any connection. | Decided |
| The gateway's forward chain allows only the declared flows that cross networks. A cross-network flow is therefore allowed in three places: the sender's output, the gateway's forward, the receiver's input. | Decided |
| The gateway has no service of its own: SSH on the management interface only, forwarding enabled only there. It needs no certificate. | Proposed |
| Anti-spoofing on the gateway: a flow's source address is accepted only on the interface of its own network. | Proposed |
| The gateway logs dropped forwards (rate-limited), so attempts to cross between the networks are visible. | Proposed |
| `verify.yml` also tests the crossings: from the UI server, the databases and the other internal networks are unreachable; from the back ends, nothing can start a connection towards the UI network. | Proposed |
| Vagrant's NAT interface is for management only (SSH in, nothing else). | Decided |
| While provisioning, the firewall is opened to install packages and applied again at the end. | Decided |
| `verify.yml` is the firewall test (D5): allowed flows work, everything else, including the outside, is blocked. | Decided |

## 4. Secure channels and certificates

| Decision | Status |
|---|---|
| nginx stays in front of the Java service. It terminates the client TLS and opens a **new** TLS connection to Java. No plaintext inside a machine. | Decided |
| Java listens only on `127.0.0.1:8443`, over TLS, and accepts only nginx's certificate. | Decided |
| Mutual authentication on every hop between machines. | Decided |
| Health checks use HTTPS. | Decided |
| PostgreSQL accepts only TLS with a password (scram-sha-256, generated on the host and kept outside Git). Each database VM has a certificate from the Infra CA and clients verify it (`sslmode=verify-full`). Client-certificate login is a later hardening. | Decided |
| Two CAs, each self-signed: the **Infra CA** (machines) and the **Examiner CA** (examiners). Separate trust anchors, and `extendedKeyUsage` set as a second check. | Decided |
| **One certificate per VM**, valid as TLS server and client, with the machine name, loopback and all the machine's addresses as names. | Decided |
| CA scripts run on the host (the Ansible control node). CA keys never reach a VM; each VM receives only its own files. | Decided |
| Keys live in a PKCS12 keystore or files readable only by the service user, outside the database. No separate key-management server. | Proposed |
| UI server forwards the real client address in `X-Client-Origin`. nginx accepts that header only from machines listed in `origin_relays`, identified by certificate; otherwise it uses the connection's address. | Decided |

## 5. Authentication

| Decision | Status |
|---|---|
| Login is **challenge-response** with the examiner's certificate, plus the password. Both are checked in one step and any failure returns the same generic error. | Decided |
| Passwords hashed with bcrypt (cost 12 or higher, 72-byte maximum length enforced). | Decided |
| No TOTP. | Decided |
| Challenge: server nonce (at least 128 bits, single use, about 60 s) and a client nonce. The client signs `LOGIN ‖ userId ‖ serverNonce ‖ clientNonce ‖ serverId`. | Proposed |
| The UI server relays the challenge, so TLS channel binding cannot span client to Auth. Protection comes from the nonces, `serverId` and the purpose label; the UI server is a semi-trusted relay. | Proposed |
| Brute-force protection: nginx `limit_req` on login routes; per-account exponential backoff (not a hard lock); generic errors; every attempt logged to `auth_log`. | Decided |
| Auth Manager issues short-lived signed JWTs (about 5 to 15 minutes) with `sub`, `role`, `jti`, `amr`, and a refresh token. | Proposed |
| Case Manager verifies tokens **locally** with Auth's public key. It does not poll Auth. | Proposed |
| Refresh tokens are rotated; presenting a used one revokes the whole family. Auth stores only their hash. | Proposed |

Examiner certificates come from the lab's own Examiner CA, after an admin checks the person's identity.
The Portuguese Citizen Card was considered and rejected: every employee would have to activate its signature and keep a PIN letter.

## 6. Sessions

**Decided: server-side sessions.** The employee gets an opaque HttpOnly cookie.
`session-database` maps its hash to the user, role, the access token and the refresh token (both encrypted with a key in the UI keystore).
The UI attaches the token when calling Auth and Case Manager.

- Logout and revocation are instant (revoke the row). The token never reaches the employee's machine.
- Sessions have idle and absolute expiry.
- Cost: the UI server and session database become high-value targets.
  A compromised UI server can use the tokens of users who log in through it, but it cannot mint tokens or forge examiner signatures.
- The password passes through the UI server, so that server sees it in plaintext. Open (section 10).

## 7. Authorisation, audit, evidence

| Decision | Status |
|---|---|
| The token carries identity and role. **Case assignment is checked in the Case database on every request.** Assignments change, so they are not in the token. | Proposed |
| `audit_log` has `source_ip` and an `origin` column (`internal` or `external`), derived from the forwarded address and never supplied by the client. | Decided |
| The audit log is append-only and **hash-chained** (each row stores the hash of the previous one). | Proposed |
| Authentication events go to `auth_log` in the Auth database, not to the case audit log. | Proposed |
| Evidence is a separate table. **One evidence item belongs to one case.** | Decided |
| Every check of an evidence item is a row in `integrity_checks`. | Decided |
| Chain of custody: every handover is a row in `custody_events`; a transfer points at its signed action. | Decided |
| Roles: `admin`, `manager`, `examiner` (the team's role set). | Decided |
| Evidence integrity: plain SHA-256 (comparable with hashes given by outside parties) plus HMAC-SHA256 (detects tampering; key in the Case Manager keystore). Based on `FileMAC`. | Proposed |
| Signed actions (result validation, report release, evidence transfer, case assignment) are signed with the **examiner's own key** on their workstation (based on `FileSignature`, SHA256withRSA). The signed statement includes the case, item, hash, time and a nonce. | Decided |
| Case Manager verifies a signature against the certificate sent with it: chain to the Examiner CA, validity dates, key usage, not in `revoked_certs`, and `CN` equals the authenticated user. This needs no link from Case Manager to Auth. | Proposed |
| Revocation is an admin-maintained table, no internet access needed. A revoked certificate does not invalidate earlier signatures. | Proposed |
| Per-case encryption key (from the report): a data key per case, wrapped by a key-encryption key in the Case Manager keystore, stored wrapped in `cases`. Rotation means re-wrapping. | Proposed |
| Administrators manage accounts but must not read evidence (separation of duties, from the report). | Decided (report) |

Limitation to state in the report: a key file can be copied, so non-repudiation rests on the passphrase and policy, not on hardware.
A hardware token holding the key is the upgrade.

## 8. Databases

Schemas and test rows are in `infra/sql/<machine>/`, applied by Ansible on every provision, so every statement is repeatable:
[session](../infra/sql/session-database/schema.sql), [auth](../infra/sql/auth-database/schema.sql), [case manager](../infra/sql/case-manager-database/schema.sql).
Database names and users are the team's: `sessions` / `employee_ui`, `auth` / `auth_server`, `cases` / `case_manager`.
Tested on a local PostgreSQL 17 (the VMs run 16): schemas and seeds applied twice without error, grants and append-only triggers enforced, audit chain recomputed independently.

- Tables belong to `postgres`. Each application role has only the grants in its file.
- No cross-database foreign keys; `user_id` is the Auth user id, carried in the token `sub`.
- Append-only tables (`auth_log`, `audit_log`, `evidence_items`, `signed_actions`) have no `UPDATE` or `DELETE` grant and a trigger that rejects them.
- The audit chain's hash depends on how fields are formatted (UTC, microseconds, `jsonb` text); a verifier must format them identically.

| Database | Tables |
|---|---|
| `sessions` | `sessions` |
| `auth` | `users`, `user_certs`, `login_challenges`, `refresh_tokens`, `auth_log` |
| `cases` | `cases`, `case_assignments`, `evidence_items`, `integrity_checks`, `reports`, `signed_actions`, `custody_events`, `revoked_certs`, `audit_log` |

## 9. Rejected alternatives

| Alternative | Why not |
|---|---|
| Docker phase | The repo already builds the VMs with Vagrant. |
| Case Manager polls Auth | Adds a link and a dependency; local verification of a signed token avoids both. |
| Key-management server (Vault) | Another VM, firewall hole and bootstrap problem for little gain. Named in the report as the production upgrade. |
| Root CA with two intermediates | Needs the same anchors per verifier to keep the separation, so it gives little for a prototype. Named as the production layout. |
| TOTP second factor | Replaced by challenge-response with the examiner certificate. |
| Citizen Card for signatures | Activation and PIN logistics for all employees. |
| Stateless JWT held by the client | Revocation is hard, and `session-database` already exists. |

## 10. Open and parked

1. Custom cryptographic protocol (D4): not defined. Candidates are the login challenge-response or the evidence transfer.
2. How the UI server tells Case Manager the real user and client origin, and how `internal` and `external` are defined (address ranges). Parked.
3. The password reaches the UI server in plaintext. Accepted for now?
4. Permissions per role (what `admin`, `manager` and `examiner` may do) are not defined yet. Administrators must not read evidence.
5. Evidence Manager and the forensic network: skipped for now. `evidence_items.ref` and `reports.content_ref` point at it.
6. Do UNIC, PGJ and TJN need certificates from a third CA? The report lists them as certificate holders.
7. A script to issue examiner certificates (`issue-examiner.sh`) is not written.
8. Time sync: with output default-drop there is no NTP, so clocks rely on the hypervisor. VirtualBox resyncs a guest whose clock drifts by more than 10 s (Vagrantfile). A test run showed VMs 8.5 minutes behind rejecting a new certificate. Running VMs need `vagrant reload` to pick up the threshold.
9. The network diagram shows a **second Internal Firewall** between the corporate network and a DMZ with an External server. It is not in `topology.yml` yet.
10. The diagram shows React on the Employee UI. A browser cannot use the examiner's key file the way a Java client can, so where the login challenge and the validation signatures are signed (browser with WebCrypto, or a local helper) must be decided.
11. The database password is generated on the host in `.vagrant/secrets/` but nothing delivers it to the app VMs yet.

## 11. Implementation status

Merged into the team's `infra/`: roles `app`, `database`, `router`; PostgreSQL on the database VMs; schemas applied by Ansible from `infra/sql/`.
Added on top: nginx and TLS with a loopback-only Java listener, the two CAs and one certificate per VM, output default-drop with flush and reapply around provisioning, the database server certificate, and the extra checks in `verify.yml`.
Databases are created with `postgres` as owner; the schema files run as `postgres` and grant to the application role.
Verified without the VMs: Ansible syntax, template rendering for each role, the Maven build, the Java TLS listener, the SQL.
Not verified: `vagrant up` and `verify.yml` end to end, nginx and nftables syntax on a real VM.
