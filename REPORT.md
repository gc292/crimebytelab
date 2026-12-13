# CXX TechArena Esports / NewBurger / CrimeByteLab Project Report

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
| ----- | --------------------- | --- |
| Machines | [Vagrant](https://www.vagrantup.com/) 2.4.9 with [VirtualBox](https://www.virtualbox.org/) 7.2 (or [KVM/libvirt](https://libvirt.org/)); [Ubuntu Server](https://ubuntu.com/server) 24.04.5 LTS, kernel 6.8, from the [bento](https://github.com/chef/bento) box | Seven repeatable machines defined in one file (`infra/topology.yml`) |
| Provisioning | [Ansible](https://www.ansible.com/) core 2.21 (packages, certificates, database, service settings), Make, one shell script per machine for routes, firewall and services | Repeatable setup; firewall changes stay a reviewed, deliberate step |
| Application services | [OpenJDK](https://openjdk.org/) 21, built with [Maven](https://maven.apache.org/) 3.9; [Javalin](https://javalin.io/) 7.3.0 (HTTP and TLS), [Jackson](https://github.com/FasterXML/jackson) 2.23.0, [java-jwt](https://github.com/auth0/java-jwt) 4.5.0 (RS256 tokens), [bcrypt](https://github.com/patrickfav/bcrypt) 0.10.2 (cost 12); systemd 255 units | One language for the five programs; the JDK already provides TLS 1.3, AES-GCM, AES key wrap, HMAC and SHA-256 |
| Database | [PostgreSQL](https://www.postgresql.org/) 16.16 with `pgcrypto`; [JDBC driver](https://jdbc.postgresql.org/) 42.7.7 | Triggers and grants make the audit log append-only; TLS 1.3 and SCRAM-SHA-256 for the connection |
| Key management | A small Java service (`key-vault`) that stands in for [HashiCorp Vault](https://www.vaultproject.io/): AES-256 key wrap ([RFC 3394](https://www.rfc-editor.org/rfc/rfc3394)) with a key-encryption key | A key service on its own machine, without the weight of a real Vault |
| Secure channels | [WireGuard](https://www.wireguard.com/) (wireguard-tools 1.0.20210914) for employee access; TLS 1.3 with mutual authentication between all programs, X.509 certificates from two CAs made with [OpenSSL](https://www.openssl.org/) (1.1.1 or newer) and `keytool` (PKCS#12 stores) | Two independent layers (device, then program); separate trust anchors for machines and for people |
| Firewalls | [iptables](https://www.netfilter.org/) 1.8.10 (nf_tables), saved with `netfilter-persistent`; IP forwarding enabled only on the internal firewall | Default-deny on every machine, with the same rule at both ends of each allowed flow |
| Cryptography | RSA-3072 (CA, machine, employee and token keys) and SHA256withRSA signatures; AES-256-GCM (evidence files); AES-256 key wrap (case keys); HMAC-SHA256 (evidence records); SHA-256 (hashes, audit chain) | Standard primitives from the course; no home-made algorithms |
| Tests | [JUnit](https://junit.org/) 5.12.2 with Maven Surefire 3.5.4; a shell end-to-end test against a local PostgreSQL | 27 unit tests and 65 end-to-end checks |

---

## 2. Prototype

### 2.1. Virtualized Machines and Networks (D1)

The prototype is seven Ubuntu Server 24.04 virtual machines, created by Vagrant from `infra/topology.yml`, which is the single source of machines, networks and addresses. Four isolated /24 networks join them. Only the internal firewall is on more than one internal network, so every path between the UI, the Auth server and the Case Manager passes through it.

![Application network topology](resources/network/topology.png)

| Machine | Role | Networks and addresses | Size |
| ------- | ---- | ---------------------- | ---- |
| `employee` | The employee's workstation: the command-line client, the employee's TLS certificate and signing key | external 10.10.10.10; tunnel 10.10.90.2 | 2 CPU, 2 GiB |
| `employee-ui-server` | The only entry point: WireGuard endpoint and Java UI server | external 10.10.10.11; ui 10.10.20.11; tunnel 10.10.90.1 | 1 GiB |
| `internal-firewall` | Routes between the ui, auth and cases networks; forwards only the UI server's TCP/443 to Auth and the Case Manager | ui 10.10.20.254; auth 10.10.40.254; cases 10.10.50.254 | 512 MiB |
| `auth-server` | Accounts, logins, tokens, disabled accounts, revoked certificates | auth 10.10.40.11 | 512 MiB |
| `case-manager-server` | Cases, assignments, encrypted evidence, audit log | cases 10.10.50.12 | 1 GiB |
| `key-vault` | Mock key-management service: holds the key-encryption key | cases 10.10.50.32 | 512 MiB |
| `case-manager-database` | PostgreSQL: case metadata, signed actions, chain of custody, audit log | cases 10.10.50.22 | 512 MiB |

Employees reach the system only through a WireGuard tunnel (10.10.90.0/24) carried over the external network. The workstation and the UI machine are the two peers. Each generates its own key pair and keeps the private key, and the lab registers the other's public key by hand. The UI machine listens on UDP 51820 at 10.10.10.11, and each side allows only the other's tunnel address, so the tunnel carries nothing else. The Java UI server then listens only on the tunnel address (10.10.90.1:443) and demands a client certificate. Nothing is forwarded through the UI machine, since IP forwarding is off.

The hypervisor also gives every machine a management interface (`eth0`), used by Vagrant and Ansible. It lies outside the application policy and is not yet restricted (on VirtualBox each machine has its own NAT; on libvirt the machines share one network).

### 2.2. Application and Database Services (D2)

...

_(Describe the application and database services.)_

_(Size: 1/2 page.)_

### 2.3. Firewalls and Secure Channels (D3)

...

_(Describe permitted communications and secure channels._)

_(Describe also the cryptographic keys detailing how they are generated, distributed, stored, and validated.)_

_(Size: 1/2 page.)_

### 2.4. Custom Cryptographic Protocol (D4)

**Problem.** Evidence must stay confidential even if an attacker gets the evidence disk, a database dump or a backup, and one case's key must not open another case. A key kept next to the data it protects is no protection, and one global key makes a single leak total. We use **envelope encryption**: each case has its own data-encryption key (DEK) that encrypts that case's files. The DEK is stored only in wrapped (encrypted) form, and the key that wraps it, the key-encryption key (KEK), lives on a separate machine that does nothing else: the Key Vault, a mock of a service such as HashiCorp Vault. The envelope pattern is standard. What we designed is how the keys and ciphertext are bound to the case, the item, the file's hash and the employee's signed request, so that a mix-up or a change is detected.

**Participants and trust.**

- *Employee (CLI)*: hashes the file and signs the request with the employee's own key. Trusted for its own actions only.
- *UI server*: relays requests over mutual TLS. It holds no key, but it does see the evidence in clear while relaying it between two TLS links. A semi-trusted relay; closing that gap needs the end-to-end transfer protocol we drafted and did not build.
- *Case Manager*: authorises the request, creates the DEK, encrypts and decrypts. The only component that handles plaintext evidence and DEKs, so it is trusted with them.
- *Key Vault (mock)*: holds the KEK, wraps and unwraps DEKs, answers only the Case Manager's certificate. Trusted to guard the KEK.
- *Database and evidence disk*: hold ciphertext, wrapped DEKs and metadata. Not trusted for confidentiality: we assume they can be copied. Tampering with them must be detected.

**Initial keys.**

| Key | Kind | Created | Held by |
| --- | ---- | ------- | ------- |
| KEK | AES-256, 32 random bytes | once, on the host (`openssl rand`), copied only to the Key Vault machine | Key Vault, file readable by its service user only |
| Case key (DEK) | AES-256, 32 random bytes from `SecureRandom` | by the Case Manager when a case is created | Case Manager memory, briefly; on disk only wrapped (40 bytes) in `cases.wrapped_key` |
| File IV | 12 random bytes | for each file | stored in front of the ciphertext |
| Record HMAC key | 32 random bytes | once, on the host | Case Manager only, outside the database |
| Employee signing key | RSA-3072, certificate from the Employee CA | on the host (prototype) | the employee's workstation |
| Machine TLS keys | RSA-3072, certificates from the Infra CA | on the host | each machine, for the mutual TLS between programs |

**Messages.**

1. *Create a case* (Case Manager to Key Vault, mutual TLS): the Case Manager makes a DEK and asks for it to be wrapped, then stores only the wrapped value.
2. *Upload*: the employee sends the file with its SHA-256 and a signed statement (`evidence_transfer`: case, name, size, hash, signer, time, one-time number). The Case Manager checks the token, the case assignment and the statement, asks the Key Vault to unwrap the case's DEK, encrypts the file with AES-256-GCM, and stores the item with an HMAC.
3. *Download or check*: the employee sends a signed `evidence_download`. The Case Manager unwraps the DEK, decrypts (GCM verifies the tag), and then re-checks the SHA-256, the size and the record's HMAC before sending anything.

Wrap and unwrap (messages 1 and 2, illustrative values):

```
Case Manager -> Key Vault   POST https://10.10.50.32/wrap
  {"dek": "aLEr8OjHl7CqyzCjbNIc+mURyQd/XygrldZuM6hddFc="}                       (32 bytes)
Key Vault -> Case Manager   200
  {"wrappedDek": "zbl12iQxwTVxe8oSe+NOu7AaLgoocYxaTn/7plTTfpCG7hyC/8es5w=="}    (40 bytes: key + 8-byte check)

Case Manager -> Key Vault   POST https://10.10.50.32/unwrap
  {"wrappedDek": "zbl12iQxwTVxe8oSe+NOu7AaLgoocYxaTn/7plTTfpCG7hyC/8es5w=="}
Key Vault -> Case Manager   200  {"dek": "aLEr8OjHl7CqyzCjbNIc+mURyQd/XygrldZuM6hddFc="}
```

The signed statement of an upload (plain text; the employee signs exactly these bytes with SHA256withRSA, and the request carries it with the signature and the certificate):

```
CBL-SIGNED-ACTION-1
action=evidence_transfer
case=CBL-2026-0003
name=mock_evidence.txt
size=18
sha256=a0489cd26af2937bbf4c65fa2e93723082521c981ecabcefff7115ca22f3ccc1
signer=22222222-2222-4222-8222-222222222222
time=2026-12-13T00:37:31Z
nonce=931523f5f849bc62f4cbcca836e69db1
```

Encryption of the file, and what is stored:

```
IV              = 16b819e3e864f35677eef633                                  (12 random bytes)
AAD             = 396680dc-da43-4dfd-8a34-4b3c441254f2                      (case id)
                  | 573b6be6-ae55-4e4d-b673-41debdaaaf52                    (evidence id)
                  | a0489cd26af2937bbf4c65fa2e93723082521c981ecabcefff7115ca22f3ccc1   (SHA-256)
file on disk    = IV || AES-256-GCM(DEK, IV, AAD, plaintext) || 16-byte tag   (12 + 18 + 16 = 46 bytes)
database row    = id, case, name, size = 18, hash, mac, acquired_by
mac             = HMAC-SHA256(hmac.key, each field with its length in front)
```

**Why it holds.**

- *One case's key opens only that case.* A different case has a different DEK, and the file's additional data names its case, its item and its hash. A file moved to another case or item, or whose hash was changed, fails to decrypt.
- *Stealing the storage is not enough.* The disk holds ciphertext, the database holds wrapped DEKs, and the KEK is on a third machine that answers only the Case Manager.
- *A changed wrapped key is refused.* The key wrap carries an integrity check, so an altered value comes back as `400 cannot unwrap`.
- *Record fields are protected too.* GCM covers the file; the HMAC, whose key is not in the database, covers name, size, hash and who acquired it.
- *Rotating the KEK needs no re-encryption of files.* Only the 40-byte wrapped keys would be re-wrapped. (The `key_version` column is there for it; rotation is not built.)

**What the mock leaves out.** The KEK is a file (no hardware module, no seal or unseal). The Vault only wraps and unwraps: the plain DEK crosses the network inside mutual TLS in both directions, where a real Vault would generate or hold the key and do the work itself. There is no access policy beyond the one caller certificate, no audit trail in the Vault, and no key versions or rotation. The wrapped key sits in a column of the case's own row (`cases.wrapped_key`), but the wrap itself carries no case identifier; the files' additional data names the case, so a wrapped key copied into another case's row would not make that case's existing files readable. Every read or write needs the Vault, so if it is down the evidence is unavailable until it returns.

### 2.5. Demonstration Tests (D5)

...

_(List procedures used to demonstrate that security mechanisms are correct.)_

_(Size: 1/2 page.)_

## 3. Discussion

...

_(Assess how well the final prototype meets the project objective.)_

_(Size: up to 1 page)_

---

**END OF REPORT**

_(The final version of the protocol should be submitted as a PDF._)

_(For the report body, the font should be no smaller than 11pt, with standard line and character spacing.)_

_(Page size is A4.)_

_(Size restrictions: Cover: 1 page; Design: up to 4 pages; Prototype: up to 4 pages; Discussion: up to 1 page.\
**Total: up to 10 pages.**)_

_(Pages should be numbered with a label like `Page X of Y` or just `X / Y`.)_
