# Design decisions: applications and databases

Draft, 2026-11-27. Scope: Auth Manager, Case Manager, their databases, the UI server session, and the network, firewall and TLS around them.
Out of scope for now: the custom cryptographic protocol, the Evidence Manager, the forensic network.
Feeds [REPORT.md](../REPORT.md) sections 1.4, 1.5 and 2.

For the current lab implementation, use the [network considerations](NETWORK_CONSIDERATIONS.md). The TLS choices listed there as open are still under review.

Status: **Decided** = agreed in discussion. **Proposed** = suggested, nobody objected. **Open** = needs a decision (section 10).

## 1. Context

CrimeByteLab keeps digital evidence for case files and must keep it confidential, intact and accessible only to authorised users.
It must also be possible to say who accessed each item, what they did and in which context, and to prove who validated a result.
Threats named in the scenario: outside attackers, an authorised user exceeding privileges, impersonation, tampered results.

## 2. Machines and networks

Vagrant defines eight VMs and four isolated networks in `infra/topology.yml` for KVM/libvirt and VirtualBox.
The Employee UI VM will terminate WireGuard on `external` at `10.10.10.11:51820/UDP`. The Java UI server requires mTLS on the tunnel interface at `10.10.90.1:443`. The Employee workstation is the only guest planned to run a desktop.
The internal firewall connects `ui`, `auth` and `cases`. Each manager shares its segment with its own PostgreSQL server.

### WireGuard device enrolment

The lab registers peers manually to show how access is granted. Each Employee device generates its own key pair and keeps its private key. The Employee UI registers the device's public key and tunnel address. In a company, a device-management or VPN-management tool can automate enrolment and revocation. A lost or retired device should have both its WireGuard peer entry and its browser mTLS certificate revoked.

## 3. Firewall

Routing and firewall rules are pending. See the intended policy in the [network considerations](NETWORK_CONSIDERATIONS.md).

## 4. Secure channels and certificates

| Decision | Status |
|---|---|
| No reverse proxy in front of the Employee UI server: Java terminates the client mTLS itself. This leaves one TLS configuration and one hop less to secure, but exposes Java directly to the tunnel. | Decided |
| The Employee UI server listens only on the tunnel address, `10.10.90.1:443`, and requires a client certificate of the Infra CA. | Decided |
| Mutual authentication on every hop between machines. | Decided |
| Health checks use HTTPS. | Decided |
| PostgreSQL accepts only TLS with a password (scram-sha-256, generated on the host and kept outside Git). Each database VM has a certificate from the Infra CA and clients verify it (`sslmode=verify-full`). Client-certificate login is a later hardening. | Decided |
| Two CAs, each self-signed: the **Infra CA** (machines) and the **Examiner CA** (examiners). Separate trust anchors, and `extendedKeyUsage` set as a second check. | Decided |
| **One certificate per VM**, valid as TLS server and client, with the machine name, loopback and all the machine's addresses as names. | Decided |
| CA scripts run on the host (the Ansible control node). CA keys never reach a VM; each VM receives only its own files. | Decided |
| Keys live in a PKCS12 keystore or files readable only by the service user, outside the database. No separate key-management server. | Proposed |
| UI server forwards the real client address in `X-Client-Origin`. Auth and Case Manager must accept that header only from the UI server, identified by certificate. | Decided |

## 5. Authentication

| Decision | Status |
|---|---|
| Login is **challenge-response** with the examiner's certificate, plus the password. Both are checked in one step and any failure returns the same generic error. | Decided |
| Passwords hashed with bcrypt (cost 12 or higher, 72-byte maximum length enforced). | Decided |
| No TOTP. | Decided |
| Challenge: server nonce (at least 128 bits, single use, about 60 s) and a client nonce. The client signs `LOGIN ‖ userId ‖ serverNonce ‖ clientNonce ‖ serverId`. | Proposed |
| The UI server relays the challenge, so TLS channel binding cannot span client to Auth. Protection comes from the nonces, `serverId` and the purpose label; the UI server is a semi-trusted relay. | Proposed |
| Brute-force protection: UI server limits challenge and login requests to 10 per minute per client address; per-account exponential backoff (not a hard lock); generic errors; every attempt logged to `auth_log`. | Decided |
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

Vagrant defines the machines and static interfaces. The standalone Ansible playbook handles package updates and dependency installation. Java sources, CA tools and SQL schemas are available for the service setup.
