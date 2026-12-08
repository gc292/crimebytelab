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

Availability is also a goal in the report ("evidence is accessible whenever it is needed"). Denial of service is therefore in scope **at the application level**: rate limits in the UI server, request size limits, connection and query timeouts, and bounded password hashing. Flooding at the network level, a compromised hypervisor and malware inside evidence are out of scope. The single gateway is a single point of failure, to be named in the Discussion page.

## 2. Machines and networks

Vagrant defines seven VMs and four isolated networks in `infra/topology.yml` for KVM/libvirt and VirtualBox.
The Employee UI VM will terminate WireGuard on `external` at `10.10.10.11:51820/UDP`. The Java UI server requires mTLS on the tunnel interface at `10.10.90.1:443`. The Employee workstation is the only guest planned to run a desktop.
The internal firewall connects `ui`, `auth` and `cases`. The Case Manager shares its segment with its PostgreSQL server and the Key Vault. The Auth Manager and the Employee UI have no database.

**Internal access (decided, 1 December).** The existing Employee VM gets a second network card on the `ui` network (`10.10.20.10`), so one machine shows both paths: through WireGuard (external) and directly on the UI network (internal). The UI server needs a second listener on `10.10.20.11:443` with the same client-certificate rule, and the origin follows the listener. The `ui` network also holds the gateway; the default-deny rules keep the Employee away from it. Since 4 December the employee side is the command-line client only, so this second path is for the CLI, not a browser. The firewall flow is in `topology.yml`; the second listener is still to be added.

### WireGuard device enrolment

The lab registers peers manually to show how access is granted. Each Employee device generates its own key pair and keeps its private key. The Employee UI registers the device's public key and tunnel address. In a company, a device-management or VPN-management tool can automate enrolment and revocation. A lost or retired device should have both its WireGuard peer entry and its client mTLS certificate revoked.

## 3. Firewall

Default deny in both directions on every machine, written as nftables rules generated from the `flows` in `infra/topology.yml` (`make firewall`, checked by `make verify`). The internal firewall also drops, by default, what it forwards. Always allowed: loopback, replies, SSH in from the host's address only on the management interface, and DHCP there. Ports are our choice: 443 for the UI server, 8443 for the Auth and Case Manager servers, 5432 for PostgreSQL, 51820/UDP for WireGuard. The UI's earlier iptables rules are superseded. Written and rendered, not yet run on VMs. See also the [network considerations](NETWORK_CONSIDERATIONS.md).

## 4. Secure channels and certificates

| Decision | Status |
|---|---|
| No reverse proxy anywhere (decided 7 December): Java terminates TLS itself, so there is one TLS configuration and one hop less to secure. The cost is that Java is exposed directly to its callers. | Decided |
| The Employee UI server listens only on the tunnel address, `10.10.90.1:443`, and requires a client certificate of the Infra CA. The Auth and Case Manager servers listen on their own address, port 8443, over TLS, and accept only the UI server's certificate (Infra CA); the firewall lets only the UI server reach them. | Decided |
| Mutual authentication on every hop between machines. | Decided |
| Health checks use HTTPS. | Decided |
| PostgreSQL accepts only TLS with a password (scram-sha-256, generated on the host and kept outside Git). The database VM has a certificate from the Infra CA and clients verify it (`sslmode=verify-full`). Client-certificate login is a later hardening. | Decided |
| Two CAs, each self-signed: the **Infra CA** (machines) and the **Employee CA** (employees: examiners and managers). Separate trust anchors, and `extendedKeyUsage` set as a second check. | Decided |
| **One certificate per VM**, valid as TLS server and client, with the machine name, loopback and all the machine's addresses as names. | Decided |
| CA scripts run on the host (the Ansible control node). CA keys never reach a VM; each VM receives only its own files. | Decided |
| One certificate toolchain: `make pki` on the host creates the Infra CA and the Employee CA (in `pki/`, ignored by Git) and issues every machine's certificate. To keep it simple, the host also generates each machine's key (decided 4 December, replacing the earlier plan where each machine made its own key and sent a signing request). Ansible copies to each VM only its own files. Leaked host files expose every machine key, so the host is a trusted machine; stated as an accepted risk. | Decided |
| CA keys have no passphrase (the host and `pki/` are the protection); the earlier passphrase plan is dropped. A renewal routine is needed. | Decided |
| The Java servers accept client certificates of the Infra CA only, and the CLI's TLS client certificate comes from the Infra CA (as built). The Employee CA signs the employees' own certificates (examiners and managers), used for the signed login challenge and signed actions. | Decided |
| Java applications read a PKCS12 keystore (their own key and certificate) and truststore (the CA certificates they trust). The host builds them with the machine's certificate (`issue-vm-cert.sh`), and Ansible installs them in `/etc/crimebytelab/tls`. Only the three Java machines need them. Java terminates TLS itself (no nginx), so the keystore is the server's own certificate. | Proposed |
| Keys live in a PKCS12 keystore or files readable only by the service user, outside the database. The key-encryption key is the exception: it is on the Key Vault VM. | Proposed |
| UI server forwards the real client address in `X-Client-Origin`. Auth and Case Manager must accept that header only from the UI server, identified by certificate. | Decided |
| The Auth server answers only the Employee UI server, and the Key Vault only the Case Manager, checked by client certificate. The Case Manager accepts any Infra CA certificate and relies on the access token. | Decided |

## 5. Authentication

**Implemented (2026-12-08):** the login is the password and a signature with the employee's own key (the certificate challenge-response below). A nonce comes from the Auth server (`/challenge`, one for any user name, good for one attempt within 60 seconds); the client signs it with a nonce of its own and the server's name (statement `action=login`), and the Auth server checks the password, the signature (certificate of the Employee CA, named after the account, not revoked) and that the nonce was unused; any failure gives the same answer. Managers can disable and enable accounts and revoke certificates (signed commands, section 7); which accounts are disabled and which certificates revoked is saved in a file, so a restart does not undo it. Accounts and refresh tokens are kept in the Auth server's memory, so a restart ends every session. Authentication events go to its output. Access tokens last 10 minutes and a login at most 8 hours.

| Decision | Status |
|---|---|
| Login is **challenge-response** with the examiner's certificate, plus the password. Both are checked in one step and any failure returns the same generic error. | Decided |
| The examiner signs the login challenge, and every signed action, from a **command-line client** that holds their private key (PKCS12 file), not in the browser. | Decided |
| ~~Internal users log in through the browser with the browser client certificate.~~ Superseded 4 December: all employees, internal and external, use the command-line client (password and signed challenge); the browser is dropped. | Superseded |
| Accounts are created by **seed data**. Password reset is out of scope. | Decided (seed), Proposed (no reset) |
| Passwords hashed with bcrypt (cost 12 or higher, 72-byte maximum length enforced). | Decided |
| No TOTP. | Decided |
| Login uses **standard mechanisms**: TLS, the password (bcrypt) and a signed challenge. The UI server therefore sees the password in memory while forwarding it. Accepted risk: a stolen password alone is not enough, because login also needs the examiner key (CLI) or the browser client certificate. | Decided |
| Challenge: server nonce (at least 128 bits from `SecureRandom`, single use, about 60 s) and a client nonce. The client signs `LOGIN ‖ userId ‖ serverNonce ‖ clientNonce ‖ serverId`. | Proposed |
| The UI server relays the challenge, so TLS channel binding cannot span client to Auth. Protection comes from the nonces, `serverId` and the purpose label; the UI server is a semi-trusted relay. | Proposed |
| Brute-force protection: UI server limits login requests to 10 per minute per client address; per-account exponential backoff (not a hard lock); generic errors; every attempt logged by the Auth server. | Decided |
| Auth Manager issues short-lived JWTs signed with **RS256** (RSA with SHA-256, which is `SHA256withRSA` as in the labs), with claims `sub`, `role`, `jti`, `exp` (and `iss`, `aud`), plus a refresh token. There is no `amr` claim. | Decided |
| Case Manager verifies tokens **locally** with Auth's public key. It does not poll Auth. | Proposed |
| Signing-key rotation: each token names its key (`kid`); Case Manager accepts the old and the new public key during an overlap; keys reach it by deployment, since there is no Auth to Case link. An emergency rotation drops the old key at once: access tokens die, refresh tokens stay valid. | Proposed |
| Refresh tokens are rotated; presenting a used one revokes the whole family. Auth stores only their hash. | Proposed |
| Revoking access quickly: when a manager disables an account or changes a role, the UI deletes that user's sessions (all client traffic goes through the UI), and a disabled user's refresh fails. The residual window is up to 5 minutes, only for a token kept by a compromised UI. | Decided (accept the window, plus deleting sessions) |

Employee certificates, for examiners and managers, come from the lab's own Employee CA, after a manager checks the person's identity.

## 6. Sessions

**Decided: server-side sessions.** The employee gets an opaque HttpOnly cookie.
The UI server keeps, in memory, a map from its hash to the user, role, access token and refresh token. A restart logs everyone out.
The UI attaches the access token when calling the Case Manager, and renews it at the Auth Manager with the refresh token when it is about to expire.

- Logout and revocation are instant (remove the entry). The token never reaches the employee's machine.
- Sessions expire after 15 idle minutes, and 8 hours after login at the latest.
- Cost: the UI server becomes a high-value target.
  A compromised UI server can use the tokens of users who log in through it, but it cannot mint tokens or forge examiner signatures.
- The password passes through the UI server over TLS during login. Accepted risk (section 5).
- Cookie: `Secure`, `HttpOnly`, `SameSite=Strict`, the `__Host-` prefix, a new session id at login (against session fixation), and CSRF protection on state-changing calls (a token or an `Origin` check). Proposed.

## 7. Authorisation, audit, evidence

**Signed actions (implemented 2026-12-08):** assigning a user to a case, ending that access and handing in evidence are signed with the user's own key and refused without a valid signature (see section 7). **Not implemented:** the evidence transfer protocol of section 12. **Dropped (8 December):** result validation. Results are not modelled (reports, where they would be recorded, are out of scope), so the scenario's "prove who validated a result" is a stated limit of the prototype.

| Decision | Status |
|---|---|
| Permissions (decided 7 December): managers open cases, assign examiners, end their access, manage accounts and read the audit logs, and may read and upload to every case. Examiners work on the cases they are assigned. | Decided |
| Assigning and revoking case access is done by managers as **signed and logged** actions, for accountability and non-repudiation. The `assignment_revocation` action type is in the schema (added 4 December). The CLI command for the revocation is **`remove-case-access`** (renamed 4 December from `remove-case`, which wrongly suggested deleting a case): it ends one user's access to one case by setting `revoked_at` on that `case_assignments` row. The row stays, no case or evidence is deleted, and the database already allows it (the application may `UPDATE` `case_assignments` and never `DELETE`). The contract: `POST /cases/remove-access` with `{"caseId", "userId"}` (the earlier `POST /cases/remove` carried only the case id and could not say whose access to remove). The CLI and the READMEs follow it; the Case Manager does not implement it yet, and the revocation is not signed yet. | Decided |
| The token carries identity and role. **Case assignment is checked in the Case database on every request.** Assignments change, so they are not in the token. | Proposed |
| **Deny by default:** every route declares its required role, no assignment row means no access, a failed permission check means no access, and a case the caller cannot see answers 404. The caller gets the 404, while the audit log records the real reason and the response carries a request id so a failure can be traced. | Proposed |
| `internal` = the request comes through the UI app on the Employee UI network (the UI interface); `external` = it comes through WireGuard from the remote command-line client, which another team member builds. The UI server decides from the interface the request arrived on, and the Case Manager records it from the client address (10.10.20.0/24 is internal, the VPN tunnel 10.10.90.0/24 is external; any other address is recorded as external). Confirmed 7 December. | Decided |
| Case Manager takes the user's identity from the JWT (`sub`) and the origin from a statement the UI server signs for each request, bound to that request (token id, method, path, time, nonce). It proves the UI vouched for the origin, not that the origin is true: every downstream claim rests on the UI, the only component that sees the original connection. The audit log records both. | Decided (binding details proposed) |
| Each service accepts only an allow-list of caller certificates (for Case Manager, the UI server), on top of the Infra CA check. | Proposed |
| `audit_log` has `source_ip` and an `origin` column (`internal` or `external`), derived as above and never supplied by the client. | Decided |
| Audited events: every read of a case or evidence item, every failed access, and every change of accounts, roles or assignments. | Decided |
| Nobody can change the audit logs. Managers read them (decided 7 December; there is no administrator). | Decided |
| The audit log is append-only and **hash-chained** (each row stores the hash of the previous one). | Proposed |
| Authentication events are logged by the Auth server (to its output), not in the case audit log. | Decided |
| Evidence is a separate table. **One evidence item belongs to one case.** | Decided |
| Evidence arrives through the signed transfer protocol (section 12) and is stored as encrypted files (one per item, AES-256-GCM under the case key) on the Case Manager machine, standing in for the Evidence Manager. | Decided |
| Every check of an evidence item is a row in `integrity_checks`. Reading an item (download or `check`) runs the check first: decrypt (the case, item and hash are authenticated data), SHA-256, size and the HMAC of the record; the result is a row of type `access`. A download whose check fails is refused (409) and the file is not sent. | Decided |
| Downloading evidence is a signed action (`evidence_download`: case, evidence, signer, time, nonce): the one who takes the file signs for it, the statement is stored in `signed_actions` and its nonce used up before anything is read, so the audit log shows who took which file, with proof, and a captured request cannot be replayed. It also needs a valid session and access to the case. The file is held in memory while it is decrypted, which the upload limit (`MAX_UPLOAD_MB`) bounds. | Decided |
| Chain of custody: every handover is a row in `custody_events`; a transfer points at its signed action. | Decided |
| Roles: `manager` and `examiner`. There is no administrator role in the application. | Decided |
| Evidence integrity: the client sends the plain SHA-256 (comparable with hashes given by outside parties) and the Case Manager checks it against what it received. Files are stored with AES-256-GCM under the case key, with the case, item and hash as additional data, which detects later tampering. An HMAC-SHA256 over the row (case, item, name, size, hash and who acquired it), with a key kept outside the database (`hmac.key` on the Case Manager), is stored in `evidence_items.mac` and checked each time a case is read; this covers the name, size and acquirer, which the file's encryption does not. Changing them in the database is detected, even together with the hash. | Decided |
| Managers can access every case; other users (examiners) need an assignment. There is no role inside an assignment: the only roles are `manager` and `examiner` (case roles `lead`, `examiner` and `reviewer` were dropped on 7 December). | Decided |
| Signed actions (evidence transfer, case assignment, assignment revocation, revocation of a certificate) are signed with the **user's own key** on their workstation (based on `FileSignature`, SHA256withRSA). The signed statement includes the case, item, hash, time and a nonce. | Decided |
| As built (8 December): the statement is text (`CBL-SIGNED-ACTION-1`, then `name=value` lines: action, case, the user or the file's name, size and SHA-256, signer, time, nonce), and the signer signs exactly its bytes. The request carries the statement, the signature and the certificate. The Case Manager refuses unless: the statement says what the request does; the signer is the logged-in user; it is at most 5 minutes old; the certificate was issued by the Employee CA, is valid, is for signing, is not a CA, has an RSA key of at least 2048 bits and is named after the signer (CN = user id); the signature is right; the certificate is not in `revoked_certs`; and the nonce was never used. The statement, signature and certificate are stored in `signed_actions`, in the same transaction as the action, and a handover points at its statement in `custody_events`. Done for assignment, revocation, evidence upload and the commands on accounts and certificates. A result validation was dropped on 8 December (nothing in the system is a "result"). | Decided, built |
| Employee signing certificates come from the Employee CA (`make pki` issues them for the test users, `infra/ca/issue-employee-cert.sh`), valid 365 days, for signatures only: no server trusts the Employee CA for TLS. Like the machines' keys, the host generates the key, and the user's workstation gets `signing.p12` and its password. | Decided |
| Case Manager verifies a signature against the certificate sent with it: chain to the Employee CA, key usage and key strength, validity at the server's receive time (not the signer's claimed time), not in `revoked_certs`, and the certificate's subject equals the authenticated user's **id**. It also keeps the fingerprints of enrolled examiner certificates and accepts only those (pinning), so a certificate minted later by a compromised CA is not accepted until an admin enrols it. This needs no link from Case Manager to Auth. | Proposed |
| Revocation is done by a manager with the signed command `revoke-certificate <serial>` (8 December): the Auth server (which then refuses the login) and the Case Manager (table `revoked_certs`, which then refuses signed actions) each keep a list, and the command is sent to both. Repeating it is harmless. No internet access needed. A revoked certificate does not invalidate earlier signatures. | Decided, built |
| Disabling an account (8 December): a manager's signed command `disable-account <user id>`; the account cannot log in, its refresh tokens end, and the UI server ends its sessions at once. An access token already issued lasts until it expires (10 minutes). A manager cannot disable their own account. `enable-account` undoes it. | Decided, built |
| Per-case encryption key (from the report): a data key per case, wrapped by a key-encryption key held by the Key Vault (a small Java service, `apps/key-vault`), stored wrapped in `cases`. Rotation means re-wrapping. | Proposed |
| ~~Administrators manage accounts but must not read evidence.~~ With no administrator role, that separation of duties is gone: a manager manages accounts and also works with cases. State it as a limit in the report. | Superseded |
| Input validation: a strict schema per endpoint and a maximum body size. To be improved later. | Decided |
| Errors: generic messages outward, detail only in logs. Never log passwords, tokens, keys or whole certificates. | Decided |
| Rate limiting by address is done in the UI server (Java): 10 requests per minute per client address on challenge and login. | Decided |
| Database access uses **prepared statements only**. Table and column names come from a fixed list, never from input. | Decided |
| Connection pool (HikariCP): 10 connections, 3 s to obtain one, 5 s query limit, connection age 25 min, idle 5 min; connections always returned with try-with-resources. | Proposed |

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
| `cases` | `cases`, `case_assignments`, `evidence_items`, `integrity_checks`, `signed_actions`, `custody_events`, `revoked_certs`, `audit_log` |

## 9. Rejected alternatives

| Alternative | Why not |
|---|---|
| Docker phase | The repo already builds the VMs with Vagrant. (Docker is used for local application tests.) |
| Case Manager polls Auth | Adds a link and a dependency; local verification of a signed token avoids both. |
| HashiCorp Vault | More than the prototype needs; a minimal Key Vault of our own does the wrapping. Named in the report as the production upgrade. |
| Root CA with two intermediates | Needs the same anchors per verifier to keep the separation, so it gives little for a prototype. Named as the production layout. |
| TOTP second factor | Replaced by challenge-response with the examiner certificate. |
| Citizen Card for signatures | Activation and PIN logistics for all employees. |
| Stateless JWT held by the client | Revocation is hard. |
| Hashing the password on the client | The hash becomes the password (pass-the-hash). |
| A pre-shared symmetric key per user for the password | Needs a secret shared in advance with every user, which Auth would then store and protect, the very risk bcrypt avoids. |
| A password-authenticated key exchange (SRP, OPAQUE) | Strong, but complex and not covered in the labs. |
| Encrypting the password directly to Auth's RSA key | No forward secrecy: a later leak of Auth's private key would decrypt every recorded login. |
| A custom Diffie-Hellman login protocol | Limits custom cryptography to one protocol, the evidence transfer (section 12); the login uses standard mechanisms. |
| EdDSA for the JWT | Not covered in the labs; RS256 is the same primitive as `FileSignature`. |

## 10. Open and parked

1. Custom cryptographic protocol (D4): the signed evidence transfer from a field employee (CLI, over the VPN) to Case Manager, with an authenticated Diffie-Hellman key agreement inside it (draft in section 12). Teammates' proposal, adopted. To show the draft to the teacher for approval. Open: the group, the key derivation, the message encoding, resumable uploads, the maximum size.
2. Password at the UI server: accepted risk (section 5).
3. Who does what (decided 4 December): every employee uses the command-line client, built by another team member, through the UI server; external users reach it through WireGuard and internal users on the `ui` network. The firewall lets only the UI server reach Auth and Case Manager. There is no browser UI. The CLI keeps the opaque session cookie (`__Host-session`) in memory and sends it on each request, as the UI server README describes, so server-side sessions stay. The CSRF and browser-certificate items of sections 5 and 6 are moot and are to be revisited. The UI server keeps the tokens in its memory (see item 4).
4. Sessions are kept in the UI server's memory, and accounts and refresh tokens in the Auth server's, so a restart ends every session (as implemented on 7 December). The earlier plan for a sessions database and an Auth database was dropped; to list in the report as a limit.
5. Evidence storage: encrypted files on the Case Manager machine (`EVIDENCE_DIR`) stand in for the Evidence Manager and the forensic network. Open: a separate Evidence Manager VM, and its firewall flow.
6. Do UNIC, PGJ and TJN need certificates from a third CA? The report lists them as certificate holders.
7. Examiner and manager signing certificates: `infra/ca/issue-employee-cert.sh` issues them (done 8 December). Still open: how a real user gets their `signing.p12` safely, and a script to revoke a certificate (fill `revoked_certs`).
8. Time sync: with output default-drop there is no NTP, so clocks rely on the hypervisor. A test run showed VMs 8.5 minutes behind rejecting a new certificate. The VirtualBox resync threshold (10 s) is set again in the Vagrantfile; the libvirt provider has no equivalent yet.
9. The network diagram shows a **second Internal Firewall** between the corporate network and a DMZ with an External server. It is not in `topology.yml`.
10. The database password is generated on the host in `.vagrant/secrets/` but nothing delivers it to the app VMs. The application needs it as a file readable only by the service user.
11. Dropped with the Auth database: the hash chain on `auth_log`. Deferred: a `mac_key_id` column on evidence, so that the HMAC key can be rotated.
12. Key management: the Key Vault, a small Java service, holds the key-encryption key; where each other key lives and the compromise plan per key are still to be written.
13. Parked: the exact format of the signed statement and of the transfer messages (needed once the transfer protocol is built), and the testing strategy.
14. Demonstration scenarios to show (selection open): login replay refused; wrong or unregistered key refused; brute force limited; refresh-token reuse revokes the session; expired or forged JWT refused; a non-assigned examiner denied and logged; evidence tampering detected; audit-log tampering detected; a revoked certificate cannot sign; a non-assigned manager denied access to a case; the firewall tests.
15. To be reviewed: the audit hash chain serialises inserts with a global lock (a throughput ceiling), and it proves tampering only if the latest hash is kept somewhere an attacker cannot reach (for example copied to another VM, or signed periodically).
16. Who writes the message-format specification for the transfer protocol with the colleague building the CLI: to be decided later.
17. The second listener of the UI server on its `ui` address (internal access) is still to be written; its firewall flow is already in `topology.yml`.
18. The certificate merge (one toolchain, all seven machines that need a certificate, the Employee CA) is approved but not built.

## 11. Implementation status

Vagrant defines the machines and static interfaces. The standalone Ansible playbook handles package updates and dependency installation. Java sources, CA tools and SQL schemas are available for the service setup.
The Auth server, Case Manager, Key Vault, UI server and CLI work together in the local test (`infra/scripts/run-local.sh`). The default-deny firewall (`make firewall`, `make verify`) has run only on a few machines, never on the seven-machine layout.

## 12. Custom protocol draft: signed evidence transfer (D4, for review)

A field employee uploads evidence from the command-line client, over the VPN and through the UI server, to Case Manager. The UI server relays and must learn nothing.
Assumptions: the client holds the examiner's private key and knows Case Manager's public key (from the trust bundle); Case Manager knows the examiner's enrolled certificate; the user is logged in and assigned to the case.

1. Client to Case Manager: `caseId`, `X = g^x`, `nC` (client nonce). Case Manager first checks that the user is assigned to the case.
2. Case Manager to client: `transferId`, `Y = g^y`, `nS` (server nonce), and `Sign_CaseManager("XFER2" ‖ caseId ‖ X ‖ Y ‖ nC ‖ nS ‖ serverId)`.
   The client verifies the signature before going on. Both sides compute `K = g^xy` and derive keys from `K` and the transcript.
3. Client to Case Manager: the evidence encrypted under `K` (authenticated encryption), and a manifest (`caseId`, file name, size, SHA-256, acquisition time, nonce) signed with the examiner key, bound to the transcript.
4. Case Manager verifies the signature (the certificate checks in section 7), recomputes the hash and size, stores the data encrypted under the case key in the evidence database, and records `evidence_items`, a `custody_events` row (first acquisition), a signed action and the audit entries. It returns a receipt: `Sign_CaseManager("XFER4" ‖ transferId ‖ SHA-256 ‖ time)`.

Properties: end-to-end confidentiality (the UI sees only ciphertext); integrity and origin authenticity from the examiner signature; non-repudiation of the acquisition and of the receipt; replay protection from single-use nonces and the transfer id; **forward secrecy** (`x` and `y` are discarded); binding to the case, the user and the server through the labels and identifiers.

Open: the group (a standard Diffie-Hellman group or X25519), the key-derivation function (the JDK has no ready HKDF in version 21), the authenticated cipher (AES-GCM, never reusing a nonce under one key), the message encoding, resumable and large uploads, the maximum size, and who writes the specification with the colleague building the CLI (to be decided later).

Attacks to demonstrate: replay of an upload, a tampered or truncated upload, a wrong or revoked key, a relay swapping `X` or `Y` (the client detects it), an upload to a case the user is not assigned to, a modified manifest.
