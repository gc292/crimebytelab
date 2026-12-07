# Design decisions: applications and databases

Draft, 2026-11-27, updated 2026-12-07. Scope: Auth Manager, Case Manager and its database, the UI server session, and the network, firewall and TLS around them.
Out of scope for now: the custom cryptographic protocol, the Evidence Manager, the forensic network.
Feeds [REPORT.md](../REPORT.md) sections 1.4, 1.5 and 2.

For the current lab implementation, use the [network considerations](NETWORK_CONSIDERATIONS.md).

Status: **Decided** = agreed in discussion. **Proposed** = suggested, nobody objected. **Open** = needs a decision (section 10).

## 1. Context

CrimeByteLab keeps digital evidence for case files and must keep it confidential, intact and accessible only to authorised users.
It must also be possible to say who accessed each item, what they did and in which context, and to prove who validated a result.
Threats named in the scenario: outside attackers, an authorised user exceeding privileges, impersonation, tampered results.

## 2. Machines and networks

Vagrant defines seven VMs and four isolated networks in `infra/topology.yml` for KVM/libvirt and VirtualBox.
The Employee UI VM will terminate WireGuard on `external` at `10.10.10.11:51820/UDP`. The Java UI server requires mTLS on the tunnel interface at `10.10.90.1:443`. The Employee workstation is the only guest planned to run a desktop.
The internal firewall connects `ui`, `auth` and `cases`. The Case Manager shares its segment with its PostgreSQL server and the Key Vault. The Auth Manager and the Employee UI have no database.

### WireGuard device enrolment

The lab registers peers manually to show how access is granted. Each Employee device generates its own key pair and keeps its private key. The Employee UI registers the device's public key and tunnel address. In a company, a device-management or VPN-management tool can automate enrolment and revocation. A lost or retired device should have both its WireGuard peer entry and its client mTLS certificate revoked.

## 3. Firewall

Routing and firewall rules are pending. See the intended policy in the [network considerations](NETWORK_CONSIDERATIONS.md).

## 4. Secure channels and certificates

| Decision | Status |
|---|---|
| No reverse proxy in front of the Employee UI server: Java terminates the client mTLS itself. This leaves one TLS configuration and one hop less to secure, but exposes Java directly to the tunnel. | Decided |
| The Employee UI server listens only on the tunnel address, `10.10.90.1:443`, and requires a client certificate of the Infra CA. | Decided |
| Mutual authentication on every hop between machines. | Decided |
| Health checks use HTTPS. | Decided |
| PostgreSQL accepts only TLS with a password (scram-sha-256, generated on the host and kept outside Git). The database VM has a certificate from the Infra CA and clients verify it (`sslmode=verify-full`). Client-certificate login is a later hardening. | Decided |
| Two CAs, each self-signed: the **Infra CA** (machines) and the **Examiner CA** (examiners). Separate trust anchors, and `extendedKeyUsage` set as a second check. | Decided |
| **One certificate per VM**, valid as TLS server and client, with the machine name, loopback and all the machine's addresses as names. | Decided |
| CA scripts run on the host (the Ansible control node). CA keys never reach a VM; each VM receives only its own files. | Decided |
| Keys live in a PKCS12 keystore or files readable only by the service user, outside the database. The key-encryption key is the exception: it is on the Key Vault VM. | Proposed |
| UI server forwards the real client address in `X-Client-Origin`. Auth and Case Manager must accept that header only from the UI server, identified by certificate. | Decided |
| The Auth server answers only the Employee UI server, and the Key Vault only the Case Manager, checked by client certificate. The Case Manager accepts any Infra CA certificate and relies on the access token. | Decided |

## 5. Authentication

**Implemented (2026-12-07):** password login only; the certificate challenge-response below is not implemented. Accounts and refresh tokens are kept in the Auth server's memory, so a restart ends every session. Authentication events go to its output. Access tokens last 10 minutes and a login at most 8 hours.

| Decision | Status |
|---|---|
| Login is **challenge-response** with the examiner's certificate, plus the password. Both are checked in one step and any failure returns the same generic error. | Decided |
| Passwords hashed with bcrypt (cost 12 or higher, 72-byte maximum length enforced). | Decided |
| No TOTP. | Decided |
| Challenge: server nonce (at least 128 bits, single use, about 60 s) and a client nonce. The client signs `LOGIN ‖ userId ‖ serverNonce ‖ clientNonce ‖ serverId`. | Proposed |
| The UI server relays the challenge, so TLS channel binding cannot span client to Auth. Protection comes from the nonces, `serverId` and the purpose label; the UI server is a semi-trusted relay. | Proposed |
| Brute-force protection: UI server limits login requests to 10 per minute per client address; per-account exponential backoff (not a hard lock); generic errors; every attempt logged by the Auth server. | Decided |
| Auth Manager issues short-lived signed JWTs (about 5 to 15 minutes) with `sub`, `role`, `jti`, `amr`, and a refresh token. | Proposed |
| Case Manager verifies tokens **locally** with Auth's public key. It does not poll Auth. | Proposed |
| Refresh tokens are rotated; presenting a used one revokes the whole family. Auth stores only their hash. | Proposed |

Examiner certificates come from the lab's own Examiner CA, after an admin checks the person's identity.
The Portuguese Citizen Card was considered and rejected: every employee would have to activate its signature and keep a PIN letter.

## 6. Sessions

**Decided: server-side sessions.** The employee gets an opaque HttpOnly cookie.
The UI server keeps, in memory, a map from its hash to the user, role, access token and refresh token. A restart logs everyone out.
The UI attaches the access token when calling the Case Manager, and renews it at the Auth Manager with the refresh token when it is about to expire.

- Logout and revocation are instant (remove the entry). The token never reaches the employee's machine.
- Sessions expire after 15 idle minutes, and 8 hours after login at the latest.
- Cost: the UI server becomes a high-value target.
  A compromised UI server can use the tokens of users who log in through it, but it cannot mint tokens or forge examiner signatures.
- The password passes through the UI server, so that server sees it in plaintext. Open (section 10).

## 7. Authorisation, audit, evidence

**Not yet implemented (2026-12-07):** signed actions and certificate revocation; evidence download and transfer. So `integrity_checks` only gets a row at upload, and `custody_events` only at acquisition.

| Decision | Status |
|---|---|
| The token carries identity and role. **Case assignment is checked in the Case database on every request.** Assignments change, so they are not in the token. | Proposed |
| `audit_log` has `source_ip` and an `origin` column (`internal` or `external`), derived from the forwarded address and never supplied by the client. | Decided |
| The audit log is append-only and **hash-chained** (each row stores the hash of the previous one). | Proposed |
| Authentication events are logged by the Auth server (to its output), not in the case audit log. | Decided |
| Evidence is a separate table. **One evidence item belongs to one case.** | Decided |
| Every check of an evidence item is a row in `integrity_checks`. | Decided |
| Chain of custody: every handover is a row in `custody_events`; a transfer points at its signed action. | Decided |
| Roles: `manager` and `examiner`. There is no administrator role in the application. | Decided |
| Evidence integrity: the client sends the plain SHA-256 (comparable with hashes given by outside parties) and the Case Manager checks it against what it received. Files are stored with AES-256-GCM under the case key, with the case, item and hash as additional data, which detects later tampering. No separate HMAC. | Decided |
| Managers can access every case; other users need an assignment, whatever its case role. | Decided |
| Signed actions (result validation, report release, evidence transfer, case assignment) are signed with the **examiner's own key** on their workstation (based on `FileSignature`, SHA256withRSA). The signed statement includes the case, item, hash, time and a nonce. | Decided |
| Case Manager verifies a signature against the certificate sent with it: chain to the Examiner CA, validity dates, key usage, not in `revoked_certs`, and `CN` equals the authenticated user. This needs no link from Case Manager to Auth. | Proposed |
| Revocation is an admin-maintained table, no internet access needed. A revoked certificate does not invalidate earlier signatures. | Proposed |
| Per-case encryption key (from the report): a data key per case, wrapped by a key-encryption key held by the Key Vault (a small Java service, `apps/key-vault`), stored wrapped in `cases`. Rotation means re-wrapping. | Proposed |

Limitation to state in the report: a key file can be copied, so non-repudiation rests on the passphrase and policy, not on hardware.
A hardware token holding the key is the upgrade.

## 8. Databases

There is one database, of the Case Manager. Its schema and test rows are in [infra/sql/case-manager-database](../infra/sql/case-manager-database/schema.sql), written so that every statement is repeatable.
Database and user: `cases` / `case_manager`. Sessions, accounts and refresh tokens are not in a database (sections 5 and 6).
The schema was used by the Case Manager in local tests on PostgreSQL 16, the version of the VMs. Ansible installs PostgreSQL but does not apply the schema yet.

- Tables belong to `postgres`. Each application role has only the grants in its file.
- No cross-database foreign keys; `user_id` is the Auth user id, carried in the token `sub`.
- Append-only tables (`audit_log`, `evidence_items`, `signed_actions`, `custody_events`) have no `UPDATE` or `DELETE` grant and a trigger that rejects them.
- The audit chain's hash depends on how fields are formatted (UTC, microseconds, `jsonb` text); a verifier must format them identically.

| Database | Tables |
|---|---|
| `cases` | `cases`, `case_assignments`, `evidence_items`, `integrity_checks`, `reports`, `signed_actions`, `custody_events`, `revoked_certs`, `audit_log` |

## 9. Rejected alternatives

| Alternative | Why not |
|---|---|
| Docker phase | The repo already builds the VMs with Vagrant. |
| Case Manager polls Auth | Adds a link and a dependency; local verification of a signed token avoids both. |
| HashiCorp Vault | More than the prototype needs; a minimal Key Vault of our own does the wrapping. Named in the report as the production upgrade. |
| Root CA with two intermediates | Needs the same anchors per verifier to keep the separation, so it gives little for a prototype. Named as the production layout. |
| TOTP second factor | Replaced by challenge-response with the examiner certificate. |
| Citizen Card for signatures | Activation and PIN logistics for all employees. |
| Stateless JWT held by the client | Revocation is hard. |

## 10. Open and parked

1. Custom cryptographic protocol (D4): not defined. Candidates are the login challenge-response or the evidence transfer.
2. Resolved: the user comes from the token and the client address from `X-Client-Origin`. `internal` is the VPN tunnel, the ui, auth and cases networks and loopback; anything else is `external`.
3. The password reaches the UI server in plaintext. Accepted for now?
4. Resolved for the current commands: only managers create cases and give or remove access; managers read and upload to every case, others only to assigned ones. The case roles (`lead`, `examiner`, `reviewer`) do not change permissions yet.
5. Evidence Manager and the forensic network: skipped for now. `evidence_items.ref` and `reports.content_ref` point at it.
6. Do UNIC, PGJ and TJN need certificates from a third CA? The report lists them as certificate holders.
7. A script to issue examiner certificates (`issue-examiner.sh`) is not written.
8. Time sync: with output default-drop there is no NTP, so clocks rely on the hypervisor. VirtualBox resyncs a guest whose clock drifts by more than 10 s (Vagrantfile). A test run showed VMs 8.5 minutes behind rejecting a new certificate. Running VMs need `vagrant reload` to pick up the threshold.
9. The network diagram shows a **second Internal Firewall** between the corporate network and a DMZ with an External server. It is not in `topology.yml` yet.
10. The prototype client is a Java CLI, but the diagram shows React on the Employee UI. A browser cannot use the examiner's key file the way a Java client can, so where the login challenge and the validation signatures are signed (browser with WebCrypto, or a local helper) must be decided.
11. Nothing generates the database password or delivers it to the Case Manager and database VMs yet.
12. Evidence over about 1 MB is refused by the request size limit of the Employee UI server.

## 11. Implementation status

The Auth server, Case Manager, Key Vault, Employee UI server and CLI work together in the local test (`infra/scripts/run-local.sh`). On the VMs, Vagrant defines the machines, Ansible installs the dependencies and distributes certificates, and only the Employee UI server has deployment scripts. See the [project README](../README.md#current-state).
