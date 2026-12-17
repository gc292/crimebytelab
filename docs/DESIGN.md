# Design decisions: applications and databases

Scope: Auth Manager, Case Manager and its database, the UI server session, and the network, firewall and TLS around them.
Feeds [REPORT.md](../REPORT.md) sections 1.4, 1.5 and 2.

See the [network topology and communication matrix](NETWORK_CONSIDERATIONS.md).

## 1. Context

CrimeByteLab keeps digital evidence for case files and must keep it confidential, intact and accessible only to authorised users.
It must also be possible to say who accessed each item, what they did and in which context.
Threats named in the scenario: outside attackers, an authorised user exceeding privileges, impersonation, tampered results.

Availability is also a goal in the report ("evidence is accessible whenever it is needed"). Denial of service is therefore in scope **at the application level**: rate limits in the UI server, request size limits, connection and query timeouts, and bounded password hashing. Flooding at the network level, a compromised hypervisor and malware inside evidence are out of scope. The single gateway is a single point of failure.

## 2. Machines and networks

Vagrant defines seven VMs and four isolated networks in `infra/topology.yml` for KVM/libvirt and VirtualBox.
The Employee UI VM terminates WireGuard on `external` at `10.10.10.11:51820/UDP`. The Java UI server requires mTLS on the tunnel interface at `10.10.90.1:443`. The Employee workstation is the only guest running a desktop.
The internal firewall connects `ui`, `auth` and `cases`. The Case Manager shares its segment with its PostgreSQL server and the Key Vault. The Auth Manager and the Employee UI have no database.

**Employee access.** The Employee VM connects to the UI through WireGuard on the external network. This applies both on site and remotely.

### WireGuard device enrolment

The WireGuard setup script registers the peers. Each Employee device generates its own key pair and keeps its private key. The Employee UI registers the device's public key and tunnel address. In a company, a device-management or VPN-management tool can automate enrolment and revocation. A lost or retired device should have both its WireGuard peer entry and its client mTLS certificate revoked.

## 3. Firewall

Per-machine scripts configure routing and firewall rules. Firewall rules and forwarding settings persist across reboots. Reapply the routes after boot as described in the [deployment instructions](../infra/README.md).

## 4. Secure channels and certificates

- No reverse proxy anywhere: Java terminates TLS itself, so there is one TLS configuration and one hop less to secure. The cost is that Java is exposed directly to its callers.
- The Employee UI server listens only on the tunnel address, `10.10.90.1:443`, and requires a client certificate of the Infra CA. The Auth and Case Manager servers listen on their own address, port 443, over TLS, and accept only the UI server's certificate (Infra CA). Firewall rules allow only the UI server to reach them.
- Mutual TLS on Java application links. PostgreSQL uses server-authenticated TLS and SCRAM password authentication.
- Health checks use HTTPS.
- PostgreSQL accepts only TLS with a password (scram-sha-256, generated on the host and kept outside Git). The database VM has a certificate from the Infra CA and clients verify it (`sslmode=verify-full`).
- Two CAs, each self-signed: the **Infra CA** (machines) and the **Employee CA** (employees: examiners and managers). Separate trust anchors, and `extendedKeyUsage` set as a second check.
- **One certificate per VM**, valid as TLS server and client, with the machine name, loopback and all the machine's addresses as names.
- CA scripts run on the host (the Ansible control node). CA keys never reach a VM; each VM receives only its own files.
- The host generates server keys and certificates with `make pki`. The Employee VM generates its own TLS key and submits a certificate signing request through `make employee-certs`.
- The CA keys have no passphrase. Their protection depends on access controls on the host and the `pki/` directory.
- The Java servers accept client certificates of the Infra CA only, and the CLI's TLS client certificate comes from the Infra CA. The Employee CA signs the employees' own certificates (examiners and managers), used for the signed login challenge and signed actions.
- Java applications read a PKCS12 keystore (their own key and certificate) and truststore (the CA certificates they trust). The host builds them with the machine's certificate (`issue-vm-cert.sh`), and Ansible installs them in `/etc/crimebytelab/tls`. The UI, Auth, Case Manager, Key Vault and Employee CLI use these stores. Java terminates TLS itself (no nginx), so the keystore is the server's own certificate.
- Keys live in a PKCS12 keystore or files readable only by the service user, outside the database. The key-encryption key is the exception: it is on the Key Vault VM.
- UI server forwards the real client address in `X-Client-Origin`. Auth and Case Manager must accept that header only from the UI server, identified by certificate.
- The Auth server and the Case Manager answer only the Employee UI server, and the Key Vault only the Case Manager, checked by client certificate. The Case Manager also requires the access token.

## 5. Authentication

- Login is **challenge-response** with the examiner's certificate, plus the password. Both are checked in one step and any failure returns the same generic error.
- The examiner signs the login challenge, and every signed action, from a **command-line client** that holds their private key (PKCS12 file), not in the browser.
- Accounts are created by **seed data**. Password reset is out of scope.
- Passwords hashed with bcrypt (cost 12 or higher, 72-byte maximum length enforced).
- No TOTP.
- Login uses **standard mechanisms**: TLS, the password (bcrypt) and a signed challenge. The UI server therefore sees the password in memory while forwarding it. Accepted risk: a stolen password alone is not enough, because login also needs the employee signing key.
- Auth issues a single-use login challenge valid for 60 seconds. The CLI signs a login statement containing the server nonce.
- The UI server relays the challenge, so TLS channel binding cannot span client to Auth. Protection comes from the nonce, `serverId` and the purpose label; the UI server is a semi-trusted relay.
- The UI limits login attempts to ten per minute per client address.
- Auth Manager issues short-lived JWTs signed with **RS256** (RSA with SHA-256, which is `SHA256withRSA` as in the labs), with claims `sub`, `role`, `jti`, `exp` (and `iss`, `aud`), and `amr`, which says how the user proved who they are (`pwd`, `cert`), plus a refresh token.
- Case Manager verifies tokens **locally** with Auth's public key. It does not poll Auth.
- Refresh tokens are rotated; presenting a used one revokes the whole family. Auth stores only their hash.
- Revoking access quickly: when a manager disables an account or changes a role, the UI deletes that user's sessions (all client traffic goes through the UI), and a disabled user's refresh fails. The residual window is up to 10 minutes (the lifetime of an access token), only for a token kept by a compromised UI. Revoking a certificate works the same way: the logins made with it end and the UI deletes those users' sessions.

Employee certificates, for examiners and managers, come from the lab's own Employee CA, after a manager checks the person's identity.

## 6. Sessions

**Server-side sessions.** The employee gets an opaque HttpOnly cookie.
The UI server keeps, in memory, a map from its hash to the user, role, access token and refresh token. A restart logs everyone out.
The UI attaches the access token when calling the Case Manager, and renews it at the Auth Manager with the refresh token when it is about to expire.

- Logout and revocation are instant (remove the entry). The token never reaches the employee's machine.
- Sessions expire after 15 idle minutes, and 8 hours after login at the latest.
- Cost: the UI server becomes a high-value target.
  A compromised UI server can use the tokens of users who log in through it, but it cannot mint tokens or forge examiner signatures.
- The password passes through the UI server over TLS during login. Accepted risk (section 5).
- Cookie: `Secure`, `HttpOnly`, `SameSite=Strict`, the `__Host-` prefix, and a new session id at login (against session fixation).

## 7. Authorisation, audit, evidence

**Signed actions:** the login itself, assigning a user to a case, ending that access, handing in evidence, downloading evidence, revoking a certificate, and disabling or enabling an account are signed with the user's own key and refused without a valid signature (statement formats in the table below). Reading, such as `read-case`, `list-accounts` and `audit-log`, is not signed.

- Permissions: managers open cases, assign examiners, end their access, manage accounts and read the audit logs, and may read and upload to every case. Examiners work on the cases they are assigned.
- Managers sign assignments and revocations. The command `remove-case-access` ends access by setting `revoked_at` on the assignment. The case, evidence and assignment history are preserved.
- The token carries identity and role. **Case assignment is checked in the Case database on every request.** Assignments change, so they are not in the token.
- **Deny by default:** every route declares its required role, no assignment row means no access, and a failed permission check means no access. An examiner who asks for a case that is not theirs gets 403 `no access to this case` whether or not the case exists, so the answer does not reveal it; a manager who asks for a case that does not exist gets 404. The audit log records every request either way.
- Case Manager takes the user's identity from the JWT (`sub`) and the client's address from the `X-Client-Origin` header, which it believes only when the caller presents the UI server's certificate (mTLS). It proves the UI vouched for the address, not that it is true: every downstream claim rests on the UI, the only component that sees the original connection.
- Auth, Case Manager and Key Vault each accept only one caller certificate (the UI server for the first two, the Case Manager for the Key Vault), on top of the Infra CA check. The UI server accepts any Infra CA certificate and relies on the user's login.
- `audit_log` has `source_ip` (the client's tunnel address), taken from the UI server and never from the client.
- Audited events: every read of a case or evidence item, every failed access, and every change of accounts, roles or assignments.
- Nobody can change the audit logs. Managers read them with `audit-log`.
- The audit log is append-only and **hash-chained** (each row stores the hash of the previous one).
- Authentication events are logged by the Auth server (to its output), not in the case audit log.
- Evidence is a separate table. **One evidence item belongs to one case.**
- Evidence arrives through the signed transfer protocol (section 10) and is stored as encrypted files (one per item, AES-256-GCM under the case key) on the Case Manager machine, standing in for the Evidence Manager.
- Every check of an evidence item is a row in `integrity_checks`. Reading an item (download or `check`) runs the check first: decrypt (the case, item and hash are authenticated data), SHA-256, size and the HMAC of the record; the result is a row of type `access`. A download whose check fails is refused (409) and the file is not sent.
- Downloading evidence is a signed action (`evidence_download`: case, evidence, signer, time, nonce): the one who takes the file signs for it, the statement is stored in `signed_actions` and its nonce used up before anything is read, so the audit log shows who took which file, with proof, and a captured request cannot be replayed. It also needs a valid session and access to the case. The file is held in memory while it is decrypted, which the upload limit (`MAX_UPLOAD_MB`) bounds.
- Chain of custody: every handover is a row in `custody_events`; a transfer points at its signed action.
- Roles: `manager` and `examiner`. There is no administrator role in the application.
- Evidence integrity: the client sends the plain SHA-256 (comparable with hashes given by outside parties) and the Case Manager checks it against what it received. Files are stored with AES-256-GCM under the case key, with the case, item and hash as additional data, which detects later tampering. An HMAC-SHA256 over the row (case, item, name, size, hash and who acquired it), with a key kept outside the database (`hmac.key` on the Case Manager), is stored in `evidence_items.mac` and checked each time a case is read; this covers the name, size and acquirer, which the file's encryption does not. Changing them in the database is detected, even together with the hash.
- Managers can access every case; other users (examiners) need an assignment. There is no role inside an assignment: the only roles are `manager` and `examiner`.
- Signed actions (evidence transfer, case assignment, assignment revocation, revocation of a certificate) are signed with the **user's own key** on their workstation (based on `FileSignature`, SHA256withRSA). The signed statement includes the case, item, hash, time and a nonce.
- The statement is text (`CBL-SIGNED-ACTION-1`, then `name=value` lines: action, case, the user or the file's name, size and SHA-256, signer, time, nonce), and the signer signs exactly its bytes. The request carries the statement, the signature and the certificate. The Case Manager refuses unless: the statement says what the request does; the signer is the logged-in user; it is at most 5 minutes old; the certificate was issued by the Employee CA, is valid, is for signing, is not a CA, has an RSA key of at least 2048 bits and is named after the signer (CN = user id); the signature is right; the certificate is not in `revoked_certs`; and the nonce was never used. The statement, signature and certificate are stored in `signed_actions`, in the same transaction as the action, and a handover points at its statement in `custody_events`. Done for assignment, revocation, evidence upload and the commands on accounts and certificates.
- Employee signing certificates come from the Employee CA (`make pki` issues them for the test users, `infra/ca/issue-employee-cert.sh`), valid 365 days, for signatures only: no server trusts the Employee CA for TLS. Like the machines' keys, the host generates the key, and the user's workstation gets `signing.p12` and its password.
- The Case Manager verifies the Employee CA chain, key usage and strength, validity at receipt, revocation status and the match between the certificate subject and authenticated user ID. It records the certificate fingerprint with the action.
- Revocation is done by a manager with the signed command `revoke-certificate <serial>`: the Auth server (which then refuses the login) and the Case Manager (table `revoked_certs`, which then refuses signed actions) each keep a list, and the command is sent to both. Repeating it is harmless. No internet access needed. A revoked certificate does not invalidate earlier signatures.
- Disabling an account: a manager's signed command `disable-account <user id>`; the account cannot log in, its refresh tokens end, and the UI server ends its sessions at once. An access token already issued lasts until it expires (10 minutes). A manager cannot disable their own account. `enable-account` undoes it.
- Revoking a certificate also ends the sessions of the users who logged in with it: the Auth server remembers the certificate serial of each login, revoking it ends those logins, and the UI server removes those users' sessions. An access token already issued lasts until it expires (10 minutes).
- Case numbers are issued by the Case Manager from a database sequence, `CBL-<year>-<counter>`, and never typed by the client, so they are unique and cannot be chosen.
- Managers' views: `list-accounts` shows every account, whether it is disabled and the serials of the certificates it logged in with (what `revoke-certificate` needs); `audit-log` shows the latest audit entries, of one case if asked, and whether the hash chain is intact; `read-case` also shows a manager who has, or had, access to the case. They only read, so they need the access token and the manager role but no signature. Reading the audit log is itself audited.
- Per-case encryption key (from the report): a data key per case, wrapped by a key-encryption key held by the Key Vault (a small Java service, `apps/key-vault`), stored wrapped in `cases`. Rotation means re-wrapping.
- Input validation: a strict schema per endpoint and a maximum body size.
- Errors: generic messages outward, detail only in logs. Never log passwords, tokens, keys or whole certificates.
- Rate limiting by address is done in the UI server (Java): 10 logins per minute per client address (`LOGIN_ATTEMPTS_PER_MINUTE`); asking for the challenge, which each login needs first, allows three times as many.
- Database access uses **prepared statements only**. Table and column names come from a fixed list, never from input.

A software key can be copied, so non-repudiation depends on the protection of the key and its passphrase.

## 8. Databases

There is one database, of the Case Manager. Its schema and test rows are in [infra/sql/case-manager-database](../infra/sql/case-manager-database/schema.sql), written so that every statement is repeatable.
Database and user: `cases` / `case_manager`. Sessions, accounts and refresh tokens are not in a database (sections 5 and 6).
PostgreSQL 16 runs on the database VM. `make databases` applies the schema and seed data through `infra/databases.yml`.

- Tables belong to `postgres`. Each application role has only the grants in its file.
- No cross-database foreign keys; `user_id` is the Auth user id, carried in the token `sub`.
- Append-only tables (`audit_log`, `evidence_items`, `signed_actions`, `custody_events`) have no `UPDATE` or `DELETE` grant and a trigger that rejects them.
- The audit chain's hash depends on how fields are formatted (UTC, microseconds, `jsonb` text); a verifier must format them identically.

| Database | Tables                                                                                                                              |
| -------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| `cases`  | `cases`, `case_assignments`, `evidence_items`, `integrity_checks`, `signed_actions`, `custody_events`, `revoked_certs`, `audit_log` |

## 9. Rejected alternatives

| Alternative                                          | Why not                                                                                                                         |
| ---------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| Docker phase                                         | The repo builds the VMs with Vagrant. (Docker is used for local application tests.)                                     |
| Case Manager polls Auth                              | Adds a link and a dependency; local verification of a signed token avoids both.                                                 |
| HashiCorp Vault                                      | More than the prototype needs; a minimal Key Vault of our own does the wrapping. |
| Root CA with two intermediates                       | Needs the same anchors per verifier to keep the separation, so it gives little for a prototype. |
| TOTP second factor                                   | Replaced by challenge-response with the examiner certificate.                                                                   |
| Citizen Card for signatures                          | Activation and PIN logistics for all employees.                                                                                 |
| Stateless JWT held by the client                     | Revocation is hard.                                                                                                             |
| Hashing the password on the client                   | The hash becomes the password (pass-the-hash).                                                                                  |
| A pre-shared symmetric key per user for the password | Needs a secret shared in advance with every user, which Auth would then store and protect, the very risk bcrypt avoids.         |
| A password-authenticated key exchange (SRP, OPAQUE)  | Strong, but complex and not covered in the labs.                                                                                |
| Encrypting the password directly to Auth's RSA key   | No forward secrecy: a later leak of Auth's private key would decrypt every recorded login.                                      |
| A custom Diffie-Hellman login protocol               | Limits custom cryptography to one protocol, the evidence transfer (section 10); the login uses standard mechanisms.             |
| EdDSA for the JWT                                    | Not covered in the labs; RS256 is the same primitive as `FileSignature`.                                                        |

## 10. Signed evidence transfer (D4)
The CLI signs the evidence metadata and file hash. The UI relays the plaintext over separate mTLS connections. The Case Manager verifies the signature, size and hash, then encrypts the file under the case key. See [the protocol and message example](../REPORT.md#24-custom-cryptographic-protocol-d4).
