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

**Permitted communications.** Server application interfaces use default-deny iptables rules, saved with `netfilter-persistent`. The Internal Firewall forwards only UI-to-Auth and UI-to-Case Manager traffic listed below; its `FORWARD` policy is DROP. Server rules restrict the remaining flows to their designated callers and established replies. Other new application connections are blocked.

| Flow | From to | Protocol | Protection |
| -------------- | ------------------------------ | -------------- | ------------------------------------------ |
| Employee access | employee to UI (10.10.10.11; inside the tunnel 10.10.90.1) | UDP 51820, then TCP 443 inside it | WireGuard, then mutual TLS 1.3, then the login |
| UI to servers | UI 10.10.20.11 to Auth 10.10.40.11 and to the Case Manager 10.10.50.12 | TCP 443 | mutual TLS 1.3; each accepts only the UI's certificate |
| Database | Case Manager to 10.10.50.22 | TCP 5432 | TLS 1.3, server certificate verified, SCRAM password; only that role and address |
| Keys | Case Manager to Key Vault 10.10.50.32 | TCP 443 | mutual TLS 1.3; accepts only the Case Manager's certificate |

**Secure channels.** The VPN authenticates the *device*: the two WireGuard peers know each other's public key and accept packets only from the other's tunnel address. Inside the tunnel, mutual TLS authenticates the *program*, and the login and signed actions authenticate the *person*. Internal Firewall INPUT/OUTPUT drops traffic on its three application interfaces; IPv6 application traffic and forwarding are blocked.

**Cryptographic keys.**

| Key | Generated | Distributed | Stored | Validated |
| --------------- | ------------------- | -------------------- | --------------------------- | ------------------- |
| WireGuard pairs | `wg genkey` on each end | only public keys, by a script on the host | `/etc/wireguard`, mode 600 | each peer knows the other's public key |
| Infra CA and machine TLS keys | RSA-3072, on the host (the employee machine makes its own key) | each machine gets only its own key and certificate; the CA key never leaves the host | `/etc/crimebytelab/tls`, service user only | chain to the Infra CA, validity, names, the one expected caller |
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

**What the prototype achieves.** The evidence is encrypted at rest under one key per case, and those keys are stored only wrapped by a key-encryption key on a separate machine, so a copy of the disk, the database or a backup reveals no evidence content (case titles and file names are stored in clear), and one case's key opens no other case. Every read of an item re-checks its encryption tag, its hash, its size and the HMAC of its record, so a changed or moved file or a changed record is detected and never handed out. Access follows least privilege: examiners reach only the cases they are assigned to, and the check is made in the database on every request. Every request is authenticated three times, by the VPN (the device), mutual TLS (the program) and the login (the person), and every action that changes something is signed with the employee's own key, which gives non-repudiation and means a stolen session can read but cannot act. Every request with a valid token, refusals included, is written to an append-only, hash-chained audit log, with signed actions and custody events kept as proof.

**Attacks.** The system protects against the following types of attack:

- **Eavesdropping and man-in-the-middle:** all traffic runs inside WireGuard and mutual TLS 1.3, and each server accepts only the certificate of its one expected caller.
- **Server and client impersonation:** every machine and program proves its identity with a certificate issued by our own CA before any data is exchanged.
- **Stolen or guessed passwords:** a login needs both the password and a signature over a one-time challenge with the employee's private key.
- **Session hijacking:** the client holds only an opaque cookie, the tokens stay on the UI server, and a stolen session cannot perform actions because they require the employee's signature.
- **Replay:** login challenges are single-use, refresh tokens are single-use, and signed actions carry a nonce and a timestamp, so a recorded request sent again is refused.
- **Request forgery and tampering:** a signed action is bound to its case, item, file hash and signer, so a changed or redirected request fails verification.
- **Unauthorised access and privilege escalation:** role-based access with per-case assignment, checked in the database on every request, keeps examiners out of cases they are not assigned to.
- **Theft of disks, database dumps or backups:** evidence is encrypted with a per-case key, stored only wrapped by a key-encryption key held on a separate machine.
- **Evidence tampering and substitution:** AES-GCM with the case, item and hash as additional data, plus the record HMAC, detects a changed byte, a changed record or a file moved to another item or case.
- **Repudiation:** sensitive actions are signed with the employee's own key and recorded, so they cannot later be denied.
- **Audit log tampering by the application:** the log is append-only (no update or delete rights, enforced by a trigger) and hash-chained.
- **Lateral movement after a compromise:** network segmentation and default-deny firewalls limit what a compromised machine can reach, and the evidence, its keys and its database sit in the most protected network.
- **External network access and scanning:** only the WireGuard port is exposed to the employee network; everything else is dropped.
- **Compromised accounts or keys:** a manager can disable an account or revoke a signing certificate, which ends open sessions immediately and survives restarts.

**Simplifications.** Because of limited time and resources, and because this is a prototype without the infrastructure of a real laboratory, some parts were simplified:

- The Key Vault is a small service standing in for a real key-management product, with its key-encryption key in a file.
- The UI server and the Auth server have no databases of their own: the Session Store and the Corporate database of the initial design were dropped, and their data is kept inside the applications themselves (sessions in the UI server's memory; accounts, disabled accounts and revoked certificates in the Auth server's memory and a small file).
- The VPN (WireGuard) keys are not negotiated: we assume each machine already holds its own key pair and its peers' public keys.
- The employees' signing keys are generated on the administrator's machine instead of on their own devices or smart cards.
- We assume the original evidence sits on write-once storage: the prototype detects a changed file but does not prevent the change.

**Limits.** The audit log's hash chain has no key, so a database superuser could rewrite it consistently; signing the latest hash periodically, or copying it to another machine, would close this. Signing certificates are accepted on the Employee CA's word alone, without a list of each employee's enrolled certificate, so a compromised CA could issue a certificate that would be trusted. One manager holds every administrative power, with no second person needed to approve. Each service runs as a single instance, so a crash interrupts it until systemd restarts it, and the machines rely on the hypervisor to keep their clocks in step, which the token and signature checks depend on.

---

**END OF REPORT**
