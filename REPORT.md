# T58 CrimeByteLab Project Report

_(DELETE ALL INSTRUCTION LINES, like this one, AFTER COMPLETING THEM.)_

_(Update this page as you progress in the project.)_

## 1. Design

### 1.1. Business Model

![Business Model Diagram](resources/SIRS_Business_Model_Diagram.drawio.png)

[XML file](resources/SIRS_Business_Model_Diagram.drawio.xml)

### 1.2. Security Policy

- Goal: Confidentiality, Availability and Authentication.
    - Policy: Evidence is accessible only to authorized personnel, whenever it is needed.

- Goal: Integrity
    - Policy: Evidence is protected from unauthorized changes, and any tampering can be detected.

- Goal: Containment
    - Policy: Evidence is handled only in trusted, dedicated environments.

- Goal: Accountability
    - Policy: Actions are recorded, and records are protected from alteration.

- Goal: Authenticity
    - Policy: Communications with customers are verified.

- Goal: Least privilege
    - Policy: Users get only the access their role requires.

- Goal: Isolation
    - Policy: Data moves in and out of the forensic environment only through controlled channels.

### 1.3. System Architecture

![System Architecture Diagram](resources/System%20Diagram.drawio.png)

[XML file](resources/System%20Diagram.drawio.xml)

### 1.4. Security Mechanisms

**Confidentiality**

- Mechanism: Encrypted channels. Purpose: Data in transit can't be read or modified, and both endpoints are authenticated.
- Mechanism: Encrypted evidence and case files in storage, with one key per case. Purpose: Only actors cleared for a case, on a need-to-know basis, can read its files, and a breach of one case's key exposes no other case.
- Mechanism: User authentication and RBAC with per-case assignment and least privilege. There are two roles: managers, who open cases, assign examiners, manage accounts and certificates and read the audit log, and examiners. Purpose: Identify each person accessing the system and grant only the permissions their duties require: examiners reach only the cases they are assigned to, and every manager action is signed and logged.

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

_(Detailed diagram with technology choices.)_

_(Diagram should be included both in `.png` format, with adequate width, and also `.drawio` source XML format.)_

| Layer | Choice (version used) | Why |
| --------------- | ----------------------------------------------------------- | -------------------------- |
| Machines | [Vagrant](https://www.vagrantup.com/) 2.4.9 with [VirtualBox](https://www.virtualbox.org/) 7.2 (or [KVM/libvirt](https://libvirt.org/)); [Ubuntu Server](https://ubuntu.com/server) 24.04.5 LTS, kernel 6.8, from the [bento](https://github.com/chef/bento) box | Seven repeatable machines defined in one file (`infra/topology.yml`) |
| Provisioning | [Ansible](https://www.ansible.com/) core 2.21 (packages, certificates, database, service settings), Make, one shell script per machine for routes, firewall and services | Repeatable setup; firewall changes stay a reviewed, deliberate step |
| Application services | [OpenJDK](https://openjdk.org/) 21, built with [Maven](https://maven.apache.org/) 3.9; [Javalin](https://javalin.io/) 7.3.0 (HTTP and TLS), [Jackson](https://github.com/FasterXML/jackson) 2.23.0, [java-jwt](https://github.com/auth0/java-jwt) 4.5.0 (RS256 tokens), [bcrypt](https://github.com/patrickfav/bcrypt) 0.10.2 (cost 12); systemd 255 units | One language for the five programs; the JDK already provides TLS 1.3, AES-GCM, AES key wrap, HMAC and SHA-256 |
| Database | [PostgreSQL](https://www.postgresql.org/) 16.16 with `pgcrypto`; [JDBC driver](https://jdbc.postgresql.org/) 42.7.7 | Triggers and grants make the audit log append-only; TLS 1.3 and SCRAM-SHA-256 for the connection |
| Key management | A small Java service (`key-vault`) that stands in for [HashiCorp Vault](https://www.vaultproject.io/): AES-256 key wrap ([RFC 3394](https://www.rfc-editor.org/rfc/rfc3394)) with a key-encryption key | A key service on its own machine, without the weight of a real Vault |
| Secure channels | [WireGuard](https://www.wireguard.com/) (wireguard-tools 1.0.20210914) for employee access; TLS 1.3 with mutual authentication between all programs, X.509 certificates from two CAs made with [OpenSSL](https://www.openssl.org/) (1.1.1 or newer) and `keytool` (PKCS#12 stores) | Two independent layers (device, then program); separate trust anchors for machines and for people |
| Firewalls | [iptables](https://www.netfilter.org/) 1.8.10 (nf_tables), saved with `netfilter-persistent`; IP forwarding enabled only on the internal firewall | Default-deny on every machine, with the same rule at both ends of each allowed flow |
| Cryptography | RSA-3072 (CA, machine, employee and token keys) and SHA256withRSA signatures; AES-256-GCM (evidence files); AES-256 key wrap (case keys); HMAC-SHA256 (evidence records); SHA-256 (hashes, audit chain) | Standard primitives from the course; no home-made algorithms |
| Tests | [JUnit](https://junit.org/) 5.12.2 with Maven Surefire 3.5.4; a shell end-to-end test against a local PostgreSQL | 27 unit tests |

---

## 2. Prototype

### 2.1. Virtualized Machines and Networks (D1)

The prototype is seven Ubuntu Server 24.04 virtual machines, created by Vagrant from `infra/topology.yml`. Four isolated /24 networks join them. Only the internal firewall is on more than one internal network, so every path between the UI, the Auth server and the Case Manager passes through it.

![Application network topology](resources/network/topology.png){width=40%}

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

The application is five Java programs on a shared library, plus one PostgreSQL database. Each server is a systemd service run by an unprivileged user, listens on a single TCP/443 port with TLS 1.3 and mutual authentication.

| Program | What it does | State it keeps |
| --------------------------- | --------------------------------------------------- | ---------------------- |
| Employee CLI (`employee`) | The employee's interface. Hashes files and signs every action that changes something with the employee's own key, which never leaves the machine. | none; holds the key and the session cookie |
| UI server (`employee-ui-server`) | The only entry point, reached through the VPN. Forwards logins to Auth and case requests to the Case Manager; the client holds only an opaque cookie, the server holds the tokens. | sessions, in memory |
| Auth server (`auth-server`) | Checks the password and a signature over a one-time challenge, then issues an access token and a single-use refresh token. Managers disable accounts and revoke certificates here, with a signed command. | in memory, plus a small file with the disabled accounts, revoked certificates and certificate serials; no database |
| Case Manager (`case-manager-server`) | Cases, assignments, evidence upload, download and integrity check, the audit log. Checks the token, the signed statement and the user's assignment on every request; encrypts the evidence (section 2.4). | the case database and the encrypted evidence files |
| Key Vault (`key-vault`) | Mock key-management service: wraps and unwraps case keys with the key-encryption key (section 2.4). | the key-encryption key, a file |

**Database.** One PostgreSQL 16 database (`cases`) with eight tables, from the cases (each with its wrapped key) to the audit log. The Case Manager connects over TLS 1.3 with a SCRAM password, only from its own address, as a role with just the rights it needs. The evidence, integrity, signed-action, custody and audit tables are append-only (no update or delete right, and a trigger refuses both), and each audit row carries the hash of the previous one.

### 2.3. Firewalls and Secure Channels (D3)

**Permitted communications.** Every machine has its own default-deny firewall (iptables, saved with `netfilter-persistent`), and the internal firewall forwards only what the table lists (its `FORWARD` policy is drop). Replies travel back only as established traffic. No other connection is allowed between the machines. Each flow is allowed at both ends, and between networks also by the internal firewall.

| Flow | From to | Protocol | Protection |
| -------------- | ------------------------------ | -------------- | ------------------------------------------ |
| Employee access | employee to UI (10.10.10.11; inside the tunnel 10.10.90.1) | UDP 51820, then TCP 443 inside it | WireGuard, then mutual TLS 1.3, then the login |
| UI to servers | UI 10.10.20.11 to Auth 10.10.40.11 and to the Case Manager 10.10.50.12 | TCP 443 | mutual TLS 1.3; each accepts only the UI's certificate |
| Database | Case Manager to 10.10.50.22 | TCP 5432 | TLS 1.3, server certificate verified, SCRAM password; only that role and address |
| Keys | Case Manager to Key Vault 10.10.50.32 | TCP 443 | mutual TLS 1.3; accepts only the Case Manager's certificate |

**Secure channels.** The VPN authenticates the *device*: the two WireGuard peers know each other's public key and accept packets only from the other's tunnel address. Inside the tunnel, mutual TLS authenticates the *program*, and the login and signed actions authenticate the *person*. The management interface of each machine (used by Vagrant and Ansible) and the internal firewall's own input and output rules are not yet restricted.

**Cryptographic keys.**

| Key | Generated | Distributed | Stored | Validated |
| --------------- | ------------------- | -------------------- | --------------------------- | ------------------- |
| WireGuard pairs | `wg genkey` on each end | only public keys, by a script on the host | `/etc/wireguard`, mode 600 | each peer knows the other's public key |
| Infra CA and machine TLS keys | RSA-3072, on the host (the employee machine makes its own key) | each machine gets only its own key and certificate; the CA key never leaves the host | `/etc/crimebytelab/tls`, service user only | chain to the Infra CA, validity, names, the one expected caller |
| Employee CA and signing keys | RSA-3072, on the host; for signing only | `signing.p12` to the employee's machine | the employee's machine | chain, validity, signing use, user id, not revoked |
| Token key pair | RSA-3072, on the host | private key to Auth, public key to the Case Manager | Auth, mode 640 | signature, issuer, audience, expiry |

The key-encryption key and the record HMAC key are described in section 2.4. The database password is generated once on the host, set in PostgreSQL as a SCRAM hash and written to the Case Manager's settings file with restricted permissions. Session cookies and refresh tokens are random 256-bit values and only their SHA-256 is stored.

### 2.4. Custom Cryptographic Protocol (D4)

**Problem.** Evidence must stay confidential even if an attacker gets the evidence disk, a database dump or a backup, and one case's key must not open another case. We use **envelope encryption**: each case has its own data-encryption key (DEK) that encrypts that case's files. The DEK is stored only wrapped (encrypted), and the key that wraps it, the key-encryption key (KEK), lives on a separate machine, the Key Vault, a mock of a service such as HashiCorp Vault, simplified for hardware reasons. The pattern is standard; what we designed is how keys and ciphertext are bound to the case, the item, the file's hash and the employee's signed request, so that a mix-up or a change is detected.

**Participants and trust.** The *UI server* relays over mutual TLS and holds no key. The *Case Manager* authorises, creates the DEK, encrypts and decrypts; it is the only component that handles plaintext evidence and DEKs. The *Key Vault* holds the KEK, wraps and unwraps, and answers only the Case Manager. The *database and the disk* hold only ciphertext, wrapped keys and metadata, which we assume can be copied.

**Keys.** The KEK (AES-256, made on the host, kept only on the Key Vault), one DEK per case (AES-256, made by the Case Manager, stored only wrapped) and the record HMAC key (made on the host, kept only by the Case Manager). The employee, TLS and token keys are in section 2.3.

**Messages.**

1. *Create a case*: the Case Manager makes a DEK, has the Key Vault wrap it, and stores only the wrapped value.
2. *Upload*: the employee sends the file, its SHA-256 and a signed `evidence_transfer` statement; the Case Manager checks them, has the Key Vault unwrap the case's DEK, encrypts with AES-256-GCM and stores the item with an HMAC.
3. *Download or check*: after a signed `evidence_download`, the Case Manager unwraps the DEK, decrypts (GCM verifies the tag) and re-checks the hash, the size and the HMAC before sending anything.

Example, with illustrative values (shortened):

```
Case Manager -> Key Vault   POST /wrap   {"dek": "aLEr8Oj...hddFc="}
Key Vault -> Case Manager   200          {"wrappedDek": "zbl12iQ...8es5w=="}
    the 32-byte case key in; 40 bytes out, kept in the database

The employee signs:  action=evidence_transfer  case=CBL-2026-0003
    name=mock_evidence.txt  size=18  sha256=a0489cd2...3ccc1
    signer=2222...  time=...  nonce=...

On disk:  IV (12 bytes) || AES-256-GCM(case key, extra data) || tag (16 bytes)
    extra data = case id | item id | sha256
```

**Why it holds.**

- One case's key opens only that case. GCM, with the case, the item and the hash as additional data, covers the file, so a file moved elsewhere or with a changed hash fails to decrypt; the HMAC, whose key is outside the database, covers the record (name, size, hash and acquirer).
- Stealing the storage is not enough: the disk holds ciphertext, the database holds wrapped keys, and the KEK is on a third machine that answers only the Case Manager. An altered wrapped key is refused (`400 cannot unwrap`).

### 2.5. Demonstration Tests (D5)

The 27 unit tests and the end-to-end script run with `tests/run.sh`; the checks on the virtual machines were done by hand, through the VPN.

| Mechanism | Procedure | Expected and observed result |
| -------------- | -------------------------------------------------- | ------------------------------------ |
| Mutual TLS | `no-cert-test`: connect with and without the machine certificate | served; refused (`certificate_required`) |
| Login | right and wrong password; a recorded signed login sent again | 200; 401; 401 |
| Signed actions | raw requests: unsigned, for another item, stale, wrong signer, changed, replayed | all refused (400, 403, 409), nothing stored |
| Access control | an examiner reads a case before assignment, after it, after removal | 403, 200, 403 |
| Encryption and integrity | a changed byte, a deleted file, a changed record, a moved file | check fails, download refused, check recorded |
| Revocation | disable an account and revoke a certificate during an open session; restart Auth | session ends (401), logins refused, kept after restart |
| Audit log | `audit-log` after the tests | every step and refusal recorded; chain intact |

On the VMs we also checked that the blocked paths time out, and that the services recover from crashes, from stopped dependencies and from a reboot of the database machine, with their data and the audit chain intact.

## 3. Discussion

**What the prototype achieves.** The evidence is encrypted at rest under one key per case, and those keys are stored only wrapped by a key-encryption key on a separate machine, so a copy of the disk, the database or a backup reveals no evidence content (case titles and file names are stored in clear), and one case's key opens no other case. Every read of an item re-checks its encryption tag, its hash, its size and the HMAC of its record, so a changed or moved file or a changed record is detected and never handed out. Access follows least privilege: examiners reach only the cases they are assigned to, and the check is made in the database on every request. Every request is authenticated three times, by the VPN (the device), mutual TLS (the program) and the login (the person), and every action that changes something is signed with the employee's own key, which gives non-repudiation and means a stolen session can read but cannot act. Every request with a valid token, refusals included, is written to an append-only, hash-chained audit log, with signed actions and custody events kept as proof.

**Simplifications.** Some parts were simplified because this is a prototype without the infrastructure of a real laboratory. The Key Vault is a small service standing in for a real key-management product, with its key-encryption key in a file. The two demonstration accounts are written in the Auth server, and the employees' signing keys are generated on the administrator's machine instead of on their own devices or smart cards. We assume the original evidence sits on write-once storage: the prototype detects a changed file but does not prevent the change. The external entities (UNIC, PGJ and TJN), case reports and the containment of malware in the analysis environment were outside the prototype's focus.

**Limits.** Some weaknesses remain. The audit log's hash chain has no key, so a database superuser could rewrite it consistently; signing the latest hash periodically, or copying it to another machine, would close this. Signing certificates are accepted on the Employee CA's word alone, without a list of each employee's enrolled certificate, so a compromised CA could issue a certificate that would be trusted. One manager holds every administrative power, with no second person needed to approve. Each service runs as a single instance, so a crash interrupts it until systemd restarts it, and the machines rely on the hypervisor to keep their clocks in step, which the token and signature checks depend on.

---

**END OF REPORT**

_(The final version of the protocol should be submitted as a PDF._)

_(For the report body, the font should be no smaller than 11pt, with standard line and character spacing.)_

_(Page size is A4.)_

_(Size restrictions: Cover: 1 page; Design: up to 4 pages; Prototype: up to 4 pages; Discussion: up to 1 page.\
**Total: up to 10 pages.**)_

_(Pages should be numbered with a label like `Page X of Y` or just `X / Y`.)_
