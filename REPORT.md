# T58 CrimeByteLab Project Report

## 1. Design

### 1.1. Business Model

![Business Model Diagram](resources/SIRS_Business_Model_Diagram.drawio.png){height=39%}

[XML file](resources/SIRS_Business_Model_Diagram.drawio.xml)

### 1.2. Security Policy

| Goal | Policy |
| --- | --- |
| Confidentiality, Availability and Authentication. | Evidence is accessible only to authorized personnel, whenever it is needed. |
| Integrity | Evidence is protected from unauthorized changes, and any tampering can be detected. |
| Containment | Evidence is handled only in trusted, dedicated environments. |
| Accountability | Actions are recorded, and records are protected from alteration. |
| Authenticity | Communications with customers are verified. |
| Least privilege | Users get only the access their role requires. |
| Isolation | Data moves in and out of the forensic environment only through controlled channels. |

### 1.3. System Architecture

![System Architecture Diagram](resources/System%20Diagram.drawio.png){width=100% height=80%}

[XML file](resources/System%20Diagram.drawio.xml)

### 1.4. Security Mechanisms

**Confidentiality**

- Mechanism: Encrypted channels. Purpose: Data in transit can't be read or modified, and both endpoints are authenticated.
- Mechanism: Encrypted evidence and case files in storage, with one key per case. Purpose: Only actors cleared for a case, on a need-to-know basis, can read its files, and a breach of one case's key exposes no other case.
- Mechanism: User authentication and RBAC with per-case assignment and least privilege. There are two roles: managers, who open cases, assign examiners, manage accounts and certificates and read the audit log, and examiners. Purpose: Identify each person accessing the system and grant only the permissions their duties require: examiners reach only the cases they are assigned to, and case assignments and sensitive administrative actions are signed and logged.

**Isolation**

- Mechanism: Network segmentation into isolated networks (external, ui, auth and cases). Purpose: Limit what a compromise in one network can reach and keep the evidence, its keys and its database in the most protected network (cases).
- Mechanism: Default-deny filtering between networks. Purpose: Only explicitly allowed flows cross network boundaries.

**Integrity**

- Mechanism: Cryptographic hashes of evidence files, computed at acquisition and verified on every access and transfer. Purpose: Detect any modification of evidence.
- Mechanism: Write-once/read-only storage for original evidence. Purpose: Preserve originals so only copies are analyzed.

**Authenticity**

- Mechanism: Certificates issued per entity and server. Purpose: Bind each entity (examiners, managers, servers) to a public key vouched for by a trusted authority, so identities and signatures can be verified without pre-shared secrets and compromised identities can be revoked.
- Mechanism: Mutual authentication for every request or transfer. Purpose: Both sides prove their identity before data is requested, sent or accepted, so evidence reaches only legitimate parties and forged requests are rejected.
- Mechanism: Replay protection (nonces/timestamps). Purpose: Stop an attacker who captured a valid request from resending it.

**Accountability**

- Mechanism: Unique individual identities, no shared accounts. Purpose: Every action traces to one person.
- Mechanism: Tamper-evident audit logs (user, action, item, time, the client's address), stored where the logged user can't alter them. Purpose: Determine and prove who accessed what and in which context, and detect log manipulation.
- Mechanism: Chain-of-custody records. Purpose: Document every handover of an evidence item.
- Mechanism: Signed approvals and actions (case assignment, evidence uploads and downloads, revoking certificates, disabling accounts). Purpose: Non-repudiation, so a responsible person can't later deny the action.

Certificates bind each entity and server to a verifiable public key; mutual authentication uses those certificates to prove identities before any exchange; and encrypted channels then carry the authenticated exchange, so that data is only sent to, and accepted from, verified parties and cannot be read or altered in transit.

### 1.5. Technology Definition

![Technology Definition Diagram](resources/Technology_Definition_Diagram.png){height=46%}

[XML file](resources/Technology_Definition_Diagram.xml)

The diagram shows the initial full-scenario proposal. The deployed subset uses the Java stack below and omits the Session Store and Corporate databases.

| Layer | Technologies used |
| --- | --- |
| Machines | [Ubuntu](https://ubuntu.com/server) 24.04.5; [Vagrant](https://www.vagrantup.com/) 2.4.9; [VirtualBox](https://www.virtualbox.org/) 7.2 or [KVM/libvirt](https://libvirt.org/). |
| Setup | [Ansible](https://www.ansible.com/) core 2.21, Make, per-VM Bash scripts and systemd 255. |
| Applications | [OpenJDK](https://openjdk.org/) 21, [Maven](https://maven.apache.org/) 3.9, [Javalin](https://javalin.io/) 7.3.0, [Jackson](https://github.com/FasterXML/jackson) 2.23.0, [java-jwt](https://github.com/auth0/java-jwt) 4.5.0, [bcrypt](https://github.com/patrickfav/bcrypt) 0.10.2. |
| Storage | [PostgreSQL](https://www.postgresql.org/) 16 with `pgcrypto`; [JDBC](https://jdbc.postgresql.org/) 42.7.7. |
| Channels/filtering | [WireGuard](https://www.wireguard.com/) tools 1.0.20210914; [iptables](https://www.netfilter.org/) 1.8.10; TLS 1.3 negotiated in tests (Java also enables 1.2); [OpenSSL](https://www.openssl.org/) and JDK PKCS#12 stores. |
| Cryptography | RSA-3072/SHA256withRSA, RS256 JWTs, AES-256-GCM, AES-256 key wrap ([RFC 3394](https://www.rfc-editor.org/rfc/rfc3394)), HMAC-SHA256 and SHA-256. |
| Tests | [JUnit](https://junit.org/) 5.12.2, Surefire 3.5.4 and shell integration tests. |

---

## 2. Prototype

### 2.1. Virtualized Machines and Networks (D1)

The prototype is seven Ubuntu Server 24.04 virtual machines, created by Vagrant from `infra/topology.yml`. Four isolated /24 networks join them. Only the internal firewall is on more than one internal network, so every path between the UI, the Auth server and the Case Manager passes through it.

![Application network topology](resources/network/topology.png){width=99%}

| Machine | Networks and addresses | Size |
| ------------------------------ | ------------------------------------------------------ | ---------------- |
| `employee` | external 10.10.10.10; tunnel 10.10.90.2 | 2 CPU, 2 GiB |
| `employee-ui-server` | external 10.10.10.11; ui 10.10.20.11; tunnel 10.10.90.1 | 1 GiB |
| `internal-firewall` | ui 10.10.20.254; auth 10.10.40.254; cases 10.10.50.254 | 512 MiB |
| `auth-server` | auth 10.10.40.11 | 512 MiB |
| `case-manager-server` | cases 10.10.50.12 | 1 GiB |
| `key-vault` | cases 10.10.50.32 | 512 MiB |
| `case-manager-database` | cases 10.10.50.22 | 512 MiB |

Employees reach the UI server only through a WireGuard tunnel (10.10.90.0/24), described in section 2.3.

### 2.2. Application and Database Services (D2)

The application is five Java programs on a shared library, plus one PostgreSQL database. Each Java server is an unprivileged systemd service on TCP/443 with mutual TLS. Tests negotiated TLS 1.3; Java also enables TLS 1.2.

| Program | What it does | State it keeps |
| --------------------------- | --------------------------------------------------- | ---------------------- |
| Employee CLI (`employee`) | The employee's interface. Hashes files and signs login challenges, assignments, uploads/downloads and sensitive administrative actions locally with the employee's key. | none; holds the key and the session cookie |
| UI server (`employee-ui-server`) | The only entry point, reached through the VPN. Forwards logins to Auth and case requests to the Case Manager; the client holds only an opaque cookie, the server holds the tokens. | sessions, in memory |
| Auth server (`auth-server`) | Checks the password and a signature over a one-time challenge, then issues an access token and a single-use refresh token. Managers disable accounts and revoke certificates here, with a signed command. | in memory, plus a small file with the disabled accounts, revoked certificates and certificate serials; no database |
| Case Manager (`case-manager-server`) | Cases, assignments, evidence upload, download and integrity check, the audit log. Checks tokens and case access; requires signatures for the protected operations and encrypts evidence (section 2.4). | the case database and the encrypted evidence files |
| Key Vault (`key-vault`) | Mock key-management service: wraps and unwraps case keys with the key-encryption key (section 2.4). | the key-encryption key, a file |

**Database.** One PostgreSQL 16 database (`cases`) with eight tables, from the cases (each with its wrapped key) to the audit log. The Case Manager connects over TLS 1.3 with a SCRAM password, only from its own address, as a role with just the rights it needs. The evidence, integrity, signed-action, custody and audit tables are append-only (no update or delete right, and a trigger refuses both), and each audit row carries the hash of the previous one.

### 2.3. Firewalls and Secure Channels (D3)

**Permitted communications.** Server `INPUT` and `OUTPUT` policies are ACCEPT. Explicit DROP rules block unlisted traffic on application interfaces. The Internal Firewall forwards only the UI connections to Auth and Case Manager below and their established replies. Its `FORWARD` policy is DROP. Rules persist through `netfilter-persistent`.

| Flow | From to | Protocol | Protection |
| -------------- | ------------------------------ | -------------- | ------------------------------------------ |
| Employee access | Employee to UI (10.10.10.11, tunnel 10.10.90.1) | UDP 51820, then TCP 443 | WireGuard, mTLS and employee login |
| UI to servers | UI 10.10.20.11 to Auth 10.10.40.11 and Case Manager 10.10.50.12 | TCP 443 | mTLS and UI identity check |
| Database | Case Manager to 10.10.50.22 | TCP 5432 | TLS 1.3, server certificate verified, SCRAM password; only that role and address |
| Keys | Case Manager to Key Vault 10.10.50.32 | TCP 443 | mTLS and Case Manager identity check |

**Secure channels.** WireGuard protects the Employee-to-UI hop. Peers authenticate with static public keys and derive fresh session keys during the handshake. Java endpoints use mutual TLS 1.2 or 1.3. The UI requires an Infra CA client certificate. Employee login requires a password and a signed challenge. The Internal Firewall blocks local traffic on its application interfaces and IPv6 forwarding.

**Cryptographic keys.**

| Key | Generated | Distributed | Stored | Validated |
| --------------- | ------------------- | -------------------- | --------------------------- | ------------------- |
| WireGuard pairs | `wg genkey` on each end | only public keys, by a script on the host | `/etc/wireguard`, mode 600 | each peer knows the other's public key |
| Infra CA and machine TLS keys | RSA-3072, on the host (the employee machine makes its own key) | each machine gets only its own key and certificate; the CA key never leaves the host | `/etc/crimebytelab/tls`, service user only | chain to the Infra CA, validity, names and service identity where required |
| Employee CA and signing keys | RSA-3072, on the host; for signing only | `signing.p12` to the employee's machine | the employee's machine | chain, validity, signing use, user id, not revoked |
| Token key pair | RSA-3072, on the host | private key to Auth, public key to the Case Manager | Auth, mode 640 | signature, issuer, audience, expiry |

The key-encryption key and the record HMAC key are described in section 2.4. The database password is generated once on the host, set in PostgreSQL as a SCRAM hash and written to the Case Manager's settings file with restricted permissions. Session cookies and refresh tokens are random 256-bit values and only their SHA-256 is stored.

### 2.4. Custom Cryptographic Protocol (D4)

**Problem and trust.** Evidence must remain confidential if the file store or database is copied. Each case has an independent AES-256 data key (DEK). The Employee and UI handle plaintext over mTLS. Only the Case Manager can call the Key Vault. Both process plaintext DEKs. The host generates the Vault's AES-256 wrapping key (KEK) and the Case Manager's separate record HMAC key. Section 2.3 describes authentication keys.

**Case creation.** The Case Manager generates the DEK and stores only its wrapped form in PostgreSQL. These are the complete JSON exchanges with the Vault at creation and on retrieval. The test KEK is the byte sequence 0x00 through 0x1f. AES Key Wrap maps 32 bytes to 40, shown in Base64.

```
POST /wrap
{"dek":"ABEiM0RVZneImaq7zN3u/xAREhMUFRYXGBkaGxwdHh8="}
200 OK
{"wrappedDek":"0Rlso9bYSQ90Kz/utDz5akURwhh70Lm3cBZjsbbJ4nW0bgOuK5EcDg=="}
POST /unwrap
{"wrappedDek":"0Rlso9bYSQ90Kz/utDz5akURwhh70Lm3cBZjsbbJ4nW0bgOuK5EcDg=="}
200 OK
{"dek":"ABEiM0RVZneImaq7zN3u/xAREhMUFRYXGBkaGxwdHh8="}
```

**Upload.** Bob uploads the 18 bytes of `mock_evidence.txt`. His CLI signs these UTF-8 bytes with SHA256withRSA (LF separators, no final newline).

```
CBL-SIGNED-ACTION-1
action=evidence_transfer
case=CBL-2026-0003
name=mock_evidence.txt
size=18
sha256=a0489cd26af2937bbf4c65fa2e93723082521c981ecabcefff7115ca22f3ccc1
signer=22222222-2222-4222-8222-222222222222
time=2026-12-17T15:00:00Z
nonce=f76d84f15c4e4fee9c4625ced3b2997a
```

The [complete multipart example](resources/evidence-transfer.txt) includes the Base64 statement, signature, signing certificate, file and test issuer. The Case Manager returns HTTP 201 with the following JSON body.

```
{"caseId":"CBL-2026-0003","sizeBytes":18,
 "evidenceId":"5f16a3ea-14d5-40d3-a2a4-b79458856070"}
```

**Storage and retrieval.** The Case Manager checks authorisation, signature, size and digest before accepting the upload. It unwraps the DEK for AES-256-GCM. The file contains a 12-byte IV, ciphertext and a 16-byte GCM tag. The authenticated data is the internal case UUID, evidence UUID and SHA-256 hex digest joined by `|` in ASCII. Moving a file between cases or items breaks authentication. The HMAC covers the name, size, hash and acquirer. Filenames and titles remain visible. The Vault rejects altered wrapped keys with HTTP 400.

On signed `evidence_download`, the Case Manager unwraps the DEK and checks the tag, hash, size and HMAC before release. An authenticated `check-evidence` needs no signature and returns no file.

**Production.** HashiCorp Vault Transit with an HSM could restrict the Case Manager to wrapping and unwrapping, audit each operation and rotate the KEK by rewrapping DEKs without exposing them. A quorum of key holders could control unsealing.

### 2.5. Demonstration Tests (D5)

`tests/run.sh` runs the 41 unit tests and local end-to-end script. Separate VPN-based VM checks and build hashes are documented in [the validation record](docs/NETWORK_CONSIDERATIONS.md#deployment-recovery-and-ipv6-validation).

| Mechanism | Procedure | Expected and observed result |
| -------------- | -------------------------------------------------- | ------------------------------------ |
| Mutual TLS | `no-cert-test`: connect with and without the machine certificate | served; refused (`certificate_required`) |
| Login | right and wrong password; a recorded signed login sent again | 200; 401; 401 |
| Signed actions | raw requests: unsigned, for another item, stale, wrong signer, changed, replayed | all refused (400, 403, 409), nothing stored |
| Access control | an examiner reads a case before assignment, after it, after removal | 403, 200, 403 |
| Encryption and integrity | a changed byte, a deleted file, a changed record, a moved file | check fails, download refused, check recorded |
| Revocation | disable an account and revoke a personal signing certificate during an open session; restart Auth | session ends (401), logins refused, kept after restart |
| Audit log | `audit-log` + SQL | case operations/refusals recorded; links and row hashes verified |

VM checks covered dependency outages (502/500), systemd recovery from Java crashes, DB/firewall reboots, IPv6 DROP counters and backup/restore. Restored data/key fingerprints, signed downloads, integrity and audit checks passed. These checks used the existing cluster.

## 3. Discussion

**What the prototype achieves.** The prototype isolates case keys, enforces assignments and verifies evidence before release. Signed statements and custody records document who submitted or retrieved each item.

**Attacks and controls.**

- **Eavesdropping and man-in-the-middle.** WireGuard covers the Employee-to-UI hop. Java services use mTLS 1.2 or 1.3. PostgreSQL uses server-authenticated TLS 1.3 and SCRAM-SHA-256.
- **Server and client impersonation.** Java endpoints verify Infra CA certificates. Auth and Case Manager check the UI's identity on protected requests. The Vault checks the Case Manager's identity.
- **Stolen or guessed passwords.** Login also requires the employee's signature on a server challenge.
- **Session hijacking.** The UI keeps JWTs and refresh tokens. A stolen opaque cookie may allow reads or manager-only case creation. Assignments and evidence transfers still require signatures.
- **Replay.** Login challenges are single-use. Signed actions include a timestamp and nonce. Reusing a refresh token revokes its entire family.
- **Request forgery and tampering.** Changing the case, filename, size or digest in a signed upload invalidates the employee's signature.
- **Unauthorised access and privilege escalation.** The Case Manager checks roles and database assignments. Examiners receive HTTP 403 for both unknown and unassigned cases.
- **Theft of disks, database dumps or backups.** Evidence stays encrypted if the Vault's wrapping key is kept separate. Titles and filenames remain visible.
- **Evidence tampering and substitution.** AES-GCM binds files to case IDs, item IDs and hashes. Downloads require valid tags, hashes, sizes and record HMACs.
- **Repudiation.** Stored statements, certificates and signatures let reviewers verify which key signed each recorded action.
- **Audit log tampering by the application.** Database grants and triggers prevent edits and deletions. Hash links allow consistency checks.
- **Lateral movement after a compromise.** The firewall permits the UI to reach only Auth and Case Manager on TCP 443. Local rules restrict database and Vault access to the Case Manager.
- **External network access and scanning.** Only WireGuard (UDP 51820) accepts incoming traffic on the UI's external interface.
- **Compromised accounts or keys.** Disabling accounts or revoking personal signing certificates ends affected sessions and survives restarts. TLS certificates have a separate lifecycle.

**Simplifications.** The Vault holds its wrapping key in a file. The administrator generates employee signing keys and distributes WireGuard public keys. UI sessions live in memory. Auth defines demo accounts in code and persists revocations and disabled accounts in a file. The prototype detects evidence changes but assumes write-once storage for originals.

**Limits.** A database superuser could rewrite the unkeyed audit chain. An independently stored signed checkpoint would help detect such changes. A compromised Employee CA could issue trusted signing certificates because the services do not pin individual certificates. One manager can approve sensitive actions alone. Each service runs on one VM, and token and signature checks depend on synchronised clocks.

---

**END OF REPORT**
