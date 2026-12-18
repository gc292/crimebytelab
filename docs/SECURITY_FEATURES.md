# Security features by step

The security mechanisms active at each step of using CrimeByteLab, from connecting to the system to working on cases, plus the cryptography and key management behind them.
Details and reasons are in [NETWORK_CONSIDERATIONS.md](NETWORK_CONSIDERATIONS.md) and [REPORT.md](../REPORT.md).

---

## 0. Connecting to the system (before any command)

- Access only through the **WireGuard VPN**: the UI server exposes only UDP/51820 on the external network
- The Employee and UI exchange static WireGuard public keys during setup. The [WireGuard handshake](https://www.wireguard.com/protocol/) authenticates the peers and derives fresh session keys.
- Device private key generated on the device itself, never leaves it (`/etc/wireguard`, mode 600)
- Inside the tunnel, only Employee → UI on TCP/443 is accepted (no SSH, no HTTP, no transit to internal servers)
- **Mutual TLS** (TLS 1.3, TLS 1.2 allowed) with the UI server: the client must present a certificate from the Infra CA, or the handshake is refused (`certificate_required`)
- UI server listens only on the tunnel address (`10.10.90.1:443`), not on the external IP
- WireGuard authenticates the VPN peer. Mutual TLS verifies the endpoints' certificates and possession of their private keys. Login authenticates the employee with a password and a signed challenge.

## 1. Login

- **Username and password** authentication
- Passwords stored only as **bcrypt** hashes (cost 12); the 72-byte bcrypt maximum is enforced
- **Challenge-response with the employee's private key**: Auth issues a random nonce (128 bits, `SecureRandom`), and the CLI signs it together with the server's name and a purpose label (SHA256withRSA)
- Password and signature checked **in one step**: a stolen password alone is not enough
- Challenge is **single-use**, bound to the username and valid for **60 seconds**, so a recorded login cannot be replayed
- Challenge store capped at 10 000 entries (no memory exhaustion)
- A challenge is issued for **any** username, known or not, so asking does not reveal which accounts exist
- **Rate limiting per client address** (UI server): 10 login attempts per minute, 30 challenge requests per minute → HTTP 429
- **Exponential delay per account** (Auth server): after 3 wrong passwords the next attempt is considered only after 1 s, then 2 s, 4 s, … up to 5 minutes. The account is never locked for good
- Attempts on the same account are serialised, so parallel guesses cannot dodge the delay
- **Constant work for unknown users**: a dummy bcrypt hash is checked, so timing does not reveal whether the user exists
- **Generic error** ("login failed") for every failure reason; the reason goes only to the server log
- Signing certificate checked: issued by the Employee CA, valid, for signing, RSA ≥ 2048 bits, CN = user, **not revoked**
- Disabled account → refused, after the same work as a wrong password (no difference visible)
- Password typed without echo (`Console.readPassword`); the private key is in a password-protected PKCS12 file on the employee's machine
- The certificate serial used is recorded, so a manager can later revoke it
- On success, Auth issues a short-lived **JWT (RS256)** access token (10 min) with `iss`, `aud`, `sub`, `role`, `jti`, `exp` and `amr = [pwd, cert]`, plus a refresh token
- Login events logged by the Auth server (never passwords, tokens or keys)

## 2. Session (every request after login)

- **Server-side sessions**: the client gets only an opaque random cookie (256 bits); access and refresh tokens **never reach the employee's machine**
- UI server stores only the **SHA-256 of the cookie**, not the cookie itself
- Cookie flags: `__Host-` prefix, `Secure`, `HttpOnly`, `SameSite=Strict`, `Path=/`
- **New session id at every login** (against session fixation)
- **Idle timeout of 15 minutes**, **absolute timeout of 8 hours**
- `Cache-Control: no-store` on responses
- UI builds each backend request from scratch: no client header is passed on, so the client cannot inject its own `Authorization` or `X-Client-Origin`
- Client address taken from the TCP connection and forwarded as `X-Client-Origin`; the backends accept it only from the UI server's certificate
- Case Manager verifies the JWT **locally** with Auth's public key: signature, issuer, audience, required claims, expiry (2 s clock skew allowed for `iat` only)
- **Role checked on every route** (deny by default): manager-only routes return 403 to examiners
- **Case assignment checked in the database on every request**, not stored in the token
- Every request with a valid token, refusals included, is written to the **audit log** with the client's tunnel address

## 3. Token refresh (automatic)

- UI server renews the access token shortly before it expires, transparently to the user
- **Refresh token rotation**: each refresh token works once and is replaced
- **Reuse detection**: presenting a used refresh token revokes the **whole token family**
- Auth stores only the **hash** of refresh tokens
- Refresh refused if the account was disabled after login (and all of its refresh tokens are revoked)
- Refresh tokens also expire 8 hours after login (absolute limit)

## 4. Logout

- UI session removed immediately (the old cookie returns 401)
- Refresh token revoked on the Auth server
- Cookie cleared on the client

## 5. Case operations (every command after login)

- **Role-based access, deny by default**: every route declares its role (`manager` or `examiner`); examiners reach only the cases assigned to them, and the assignment is checked in the database on every request
- **No enumeration**: an examiner gets the same 403 for a case that is not theirs and for one that does not exist
- **Signed actions** cover case assignment and removal, evidence uploads and downloads, account disabling and enabling, and signing-certificate revocation. The server checks the signer, certificate, timestamp (five-minute window) and single-use nonce. A session alone can authorise other operations, including case creation by a manager.
- **Signed proof** for signed case operations is stored with the action in the same database transaction. It includes the statement, signature and signing certificate.
- **Audit log**: every request with a valid token, refusals included, is recorded with the user and the real client address. The log is **append-only** and **hash-chained**, and only managers can read it
- **Chain of custody**: each evidence handover is recorded and points at its signed statement
- **Integrity on every read**: evidence is checked (hash, size, encryption tag, record HMAC) before it is released; if any check fails, it is not sent
- **Fast revocation**: managers can disable accounts and revoke signing certificates; sessions end at once and later logins and signatures are refused

---

## Cryptographic algorithms

| Purpose | Algorithm |
| --- | --- |
| VPN tunnel | WireGuard (Curve25519 key exchange, ChaCha20-Poly1305) |
| Channels between programs | TLS 1.3 (1.2 allowed), mutual authentication, RSA-3072 certificates |
| Database connection | TLS 1.3 + SCRAM-SHA-256 password |
| Password storage | bcrypt, cost 12 |
| Login challenge and signed actions | SHA256withRSA, employee RSA-3072 keys (≥ 2048 bits accepted) |
| Access tokens | JWT RS256 (RSA-3072 + SHA-256) |
| Evidence encryption | AES-256-GCM, random 12-byte IV, 128-bit tag, case id + item id + hash as additional data |
| Wrapping case keys | AES-256 Key Wrap (RFC 3394) |
| Evidence record integrity | HMAC-SHA256, key kept outside the database |
| File hashes, audit chain, stored cookie and refresh-token hashes | SHA-256 |
| Random values | `SecureRandom`: 128-bit login nonces, 256-bit session cookies and refresh tokens, 256-bit case keys |

---

## Key Vault and envelope encryption

**How it works.** Each case has its own data-encryption key (**DEK**, AES-256), which encrypts that case's evidence files. The DEK is never stored in the clear: it is wrapped by a key-encryption key (**KEK**, AES-256) that exists only on the **Key Vault**, a separate machine. The database stores only the wrapped DEK. To encrypt or decrypt, the Case Manager sends the wrapped DEK to the Vault, gets the DEK back over mutual TLS, uses it for that operation only (it is not cached), and keeps the evidence itself.

**Separation of concerns.**

| Component | Has | Never has |
| --- | --- | --- |
| Key Vault | the KEK | evidence, the database, the encrypted files |
| Case Manager | encrypted files, wrapped DEKs, the DEK while it is in use | the KEK |
| Database | wrapped DEKs, evidence metadata | the KEK, plaintext DEKs, file contents |
| Evidence disk | ciphertext only | any key |

- The **Vault never touches data**: it receives only 32-byte keys to wrap or unwrap, never evidence
- The **Case Manager never touches the KEK**: it can only ask the Vault to wrap or unwrap
- The Vault answers **only the Case Manager** (checked by its certificate, and by firewall), and stores nothing but the KEK

**What this gives the system.**

- **Stolen storage reveals nothing**: a copy of the disk, a database dump or a backup holds only ciphertext and wrapped keys; the KEK is on another machine
- **Breaches are contained per case**: one case's key opens no other case
- **Two machines must be compromised** to read evidence offline: the Case Manager side (files + wrapped keys) **and** the Vault (KEK)
- **Tampering is detected**: GCM binds each file to its case, item and hash, so a changed or moved file fails to decrypt; an altered wrapped key is refused by the Vault
- **Cheap key rotation**: rotating the KEK means re-wrapping the small DEKs, not re-encrypting all evidence
- **Single point of control**: stopping the Vault immediately stops all decryption

**Limits (prototype).** The KEK is a file on the Vault (a real deployment would use an HSM or a KMS). The Case Manager and the Vault both see plaintext DEKs in memory. Case titles and file names are stored in clear.

### Production: HashiCorp Vault and HSM

The Key Vault is a simplified stand-in for a production key-management product. In production it would be a **HashiCorp Vault** instance, with its master key kept in an **HSM**.

- **HSM (Hardware Security Module)**: tamper-resistant hardware that generates and uses keys inside itself; the key never leaves the device, and it erases its keys if tampered with (FIPS 140-2/3 certified, PKCS#11 interface)
- **KMS (Key Management Service)**: a service that stores keys and performs operations on them through an API, with access policies, audit and rotation (e.g. AWS KMS, Google Cloud KMS); usually backed by HSMs
- **HashiCorp Vault**: software that acts as our own KMS, and can keep its master key in an HSM or a cloud KMS (auto-unseal)

What HashiCorp Vault adds over the prototype (through its Transit engine, which wraps and unwraps keys):

- **The KEK can't be exported**: it is created inside Vault, and the Case Manager can only send wrap and unwrap requests; no one gets the raw key
- **Sealed at rest, unsealed by several people**: storage is encrypted, and unsealing needs a quorum of key-holders (e.g. 3 of 5, Shamir's secret sharing), so no single admin can unlock it
- **Least privilege**: the Case Manager authenticates with its TLS certificate, and its policy allows only wrapping and unwrapping with the `cases` key, never reading, exporting or rotating it
- **Audit**: every use of the key is logged; unusual activity can be detected, and the Case Manager's access cut off immediately
- **Key rotation**: KEK versions; `rewrap` moves stored DEKs to the new version without exposing them
- **Short-lived credentials**: expiring tokens, and temporary database credentials instead of a fixed password
- **Availability**: replication and backups, instead of a single Vault machine

| Attacker gets… | Prototype (`kek.bin`) | HashiCorp Vault with an HSM |
| --- | --- | --- |
| A disk or a backup | KEK stolen | Useless: encrypted and sealed |
| Root on the Vault machine | KEK copied, usable forever, offline | Can only use the key while present, logged and revocable; can't copy it |
| A compromised Case Manager | Can unwrap any case key | Same, but every unwrap is logged and access can be cut off |
| One rogue admin | Has the key | Needs other key-holders to unseal |

In short: from "whoever has the file has the key forever" to "the key can only be used through a controlled, logged interface, and can't be copied". The same applies to the employees' signing keys (smart cards or USB tokens, so they can't be copied, which makes non-repudiation real) and to the CA keys (an offline HSM).

---

## Always on (infrastructure)

### Network
- 7 VMs on 4 isolated networks; every path between UI, Auth and Case Manager goes through the **internal firewall**
- Server `INPUT` and `OUTPUT` policies are `ACCEPT`. Explicit `DROP` rules on application interfaces block traffic outside the allowed flows. The internal firewall uses a `DROP` policy for `FORWARD`.
- Only the listed flows allowed: Employee→UI (VPN), UI→Auth, UI→Case Manager, Case Manager→DB, Case Manager→Key Vault
- **IPv6** application traffic and forwarding blocked
- Firewall rules persist across reboots (`netfilter-persistent`)

### Internal channels
- **Mutual TLS** on Java HTTPS connections supports TLS 1.2 and 1.3. The UI requires a valid Infra CA client certificate. For protected operations, Auth and Case Manager also check that the caller's certificate identifies the UI. The Key Vault checks for the Case Manager's identity.
- **PostgreSQL** uses TLS 1.3 with server certificate and hostname verification (`verify-full`). The Case Manager authenticates with SCRAM-SHA-256 from its designated address.

### PKI and keys
- Two separate CAs: **Infra CA** (machines) and **Employee CA** (people); employee certificates are for **signing only**
- CA keys **never leave the host**; each VM gets only its own key and certificate, readable only by the service user
- JWT private key only on Auth; the Case Manager has only the public key

### Database
- **Prepared statements only** (no SQL injection)
- Least-privilege database role; evidence, signed-action, custody, integrity and audit tables are **append-only** (no UPDATE/DELETE grant + trigger)

### Services
- Run as an **unprivileged user** under systemd, with only `CAP_NET_BIND_SERVICE` (`NoNewPrivileges=yes`), restarted on failure
- **Generic errors** to the outside; passwords, tokens and keys are never logged
- Request size limits and timeouts (availability)
