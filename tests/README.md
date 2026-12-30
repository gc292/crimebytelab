# Tests

```
tests/run.sh               unit tests, then the end-to-end test
tests/run.sh unit          unit tests only: needs nothing but Maven and a JDK (keytool makes the test CA)
tests/run.sh integration   end-to-end only: needs `make pki` and PostgreSQL (PGBIN names its folder)
```

If the script finds a `pg_ctl` without a server next to it (Homebrew's `libpq`), or a version that cannot read the
local test database, set `PGBIN` to the `bin` folder of a full PostgreSQL install, for example
`PGBIN=/opt/homebrew/opt/postgresql@17/bin tests/run.sh integration`.

| Level | What it is | Runs on | Size |
| --- | --- | --- | --- |
| Unit tests | JUnit, one class under test | this machine | 41 tests |
| End-to-end | the real CLI against the real servers and a real PostgreSQL | this machine, no VMs | 80 checks |
| VM checks | the same programs on the seven VMs, over WireGuard and the firewalls | the VMs, by hand | see the end |

## Unit tests (JUnit, `mvn test`)

**`StatementVerifierTest`** (common, 9 tests): the check of a signed statement, against a throwaway Employee CA made
with `keytool`. It accepts a valid statement, and refuses one made for another request, signed by someone other than
the caller, stale or from the future, with a certificate that is not from the Employee CA, changed after signing,
malformed, or missing its signature or certificate. It also checks that a certificate serial is written as lower-case
hex without leading zeros, the form `revoke-certificate` uses.

**`EvidenceStoreTest`** (Case Manager, 7 tests): the encrypted evidence files. A file survives a round trip; what is on
disk is not plaintext; a file whose hash is wrong is not stored; and a file that was changed, moved to another item or
case, read with the wrong key, or truncated is detected when read.

**`EvidenceMacTest`** (Case Manager, 3 tests): the HMAC of an evidence record. It matches its own row, any changed field
(case, item, name, size, hash, acquirer) breaks it, and another key gives another MAC.

**`TokenVerifierTest`** (Case Manager, 6 tests): the access token, with a fixed clock. It accepts a fresh token even if
the issuer's clock is up to two seconds ahead, refuses a larger skew, never extends the expiry, refuses a future
`nbf`, still checks signature, issuer and audience, and refuses missing claims and malformed headers.

**`RefreshTokensTest`** (Auth, 4 tests): certificate revocation, rotation, replay of an old token revoking its whole
family without affecting another login, logout, and the absolute expiry boundary without extending it on rotation.

**`SessionStoreTest`** (UI, 6 tests): idle expiry at 15 minutes, activity without extending the eight-hour absolute
limit, logout/cookie invalidation, renewal at five seconds remaining, refusal ending the session, and concurrent
requests sharing one refresh. A controlled clock tests the boundaries without changing machine clocks.

**`RateLimiterTest`** (UI, 1 test): ten attempts per address, refusal of the next, independent addresses and recovery
exactly at the one-minute boundary.

**`UploadLimitTest`** (Case Manager, 4 tests): recognises Jetty's wrapped per-file and total-request size
exceptions, while leaving malformed multipart and unrelated application exceptions unchanged.

**`AuthStateTest`** (Auth, 1 test): disabled accounts, revoked certificates and the certificate serials each user logged
in with are written to the state file and come back after a reload (a restart).

## End-to-end (`tests/integration.sh`)

It starts PostgreSQL and the four servers (`infra/scripts/run-local.sh --serve`, with the login rate limit raised) and
drives the Employee CLI as bob (manager) and charlie (examiner). Each run creates its own cases, so it can be repeated.
The 80 checks are in these groups:

- **Login.** bob logs in as a manager; a wrong password is refused.
- **Case numbers.** The server issues the number (`CBL-<year>-<n>`) and two cases never get the same one.
- **Signed upload and download.** The upload is stored with its custody event and a signed action; the download is a
  signed action too, stored with its signature and written to the audit log; the downloaded file is identical; an
  existing target file is not overwritten; `check-evidence` reports ok.
- **Access.** An examiner without an assignment cannot download, and the refusal leaves no signed action. After
  `assign-case` charlie can download; after `remove-case-access` charlie is refused again. A manager's `read-case`
  lists who is assigned (by name in the CLI, with "active" or "ended"); an examiner never gets that list. The CLI does
  not offer manager commands to an examiner.
- **Tampering.** A changed byte in the stored file is refused (409), a missing file is refused, a changed database
  record is caught by the HMAC; once everything is restored the check passes again, and both failed and passed checks
  are recorded in `integrity_checks`.
- **Raw HTTP to the Case Manager**, the way a client that skips the CLI could send it (with the UI server's
  certificate and a valid token). A request from the UI server with a valid token is accepted, and so is a correct signed download. A valid token sent with the certificate of the employee, auth-server or key-vault machine is refused (403): only the UI server may call the Case Manager. All of these are refused, and none is stored:
  no statement, signature or certificate (400); garbage instead of base64 (400); a statement for another evidence
  item (400); a statement signed ten minutes ago (400); a statement signed by charlie but sent as bob (403); bob's
  signature with charlie's certificate (403); a statement changed after signing (403); a self-signed certificate that
  names bob (403); the same request sent again, a replay (409); bob's signed request sent by charlie (403); charlie,
  signed correctly but not assigned (403); no token (401); a revoked certificate (403), accepted again once it is off
  the list. `check-evidence` needs no signature.
- **Login replay.** A signed login built by hand and sent straight to Auth, as a compromised UI server could, is accepted once; sent again it is refused (401, with the same message as any failed login).
- **Accounts and the TLS check.** `list-accounts` lists charlie with the serial of his certificate (compared with the
  one OpenSSL reads from the certificate file), says whether accounts are disabled, and shows no password hashes; an
  examiner is refused. `no-cert-test` reports the connection with the certificate served and the one without refused.
- **Audit log.** A manager reads it with `audit-log` and sees where each request came from; it can be limited to one
  case; an examiner is refused; it reports its hash chain intact; and a direct query checks that every row carries
  the hash of the row before it.

## What the local end-to-end test does not cover

- **The login rate limit.** The end-to-end test raises it, since it logs in many times a minute.
- **Disabling an account and revoking a certificate through Auth.** They change Auth's state file, which survives
  restarts, so a local test would leave the demonstration users locked out. The Case Manager's own revocation list is
  tested here (the revoked certificate in the raw HTTP group); the rest was checked on the VMs.
- **A caller that is not the UI server reaching the Auth server.** (The Case Manager's version of this is tested.)
- **WireGuard, the firewalls and routes**, which exist only on the VMs.
- **Very large uploads** at the default 32 MiB limit and sustained load. The VM boundary checks used a temporary 1 MiB limit.
- **Rewriting the audit chain** as a database superuser.

## VM checks (by hand)

The Java CLI was exercised from the Employee VM over WireGuard and mTLS with the real UI, Auth, Case Manager, Key Vault
and PostgreSQL services on their own VMs. The checked workflow covers login, case creation, signed evidence
upload/download, byte equality, integrity checking, and examiner access before and after assignment. Five consecutive login/list/logout
cycles passed, and the services rejected invalid tokens.

Disabling an account and revoking a certificate were checked end to end on the VMs (open sessions end at once, a new
login is refused, and the refusal survives a restart of Auth and the Case Manager); so were `list-accounts`,
`audit-log` and the assignees in `read-case`.

These checks were performed manually; `tests/integration.sh` starts a local stack and does not automate VM
provisioning or the network matrix. See [the validation record](../docs/NETWORK_CONSIDERATIONS.md#vm-validation)
for results and limits.

Recovery and IPv6 checks covered dependency outages, SIGKILL/restart of all four Java services, actual database/evidence/key/configuration restore, post-restore login/download/integrity checks, version-aware recomputation of audit hashes, and IPv6 INPUT/OUTPUT/FORWARD traffic with positive controls and DROP counters. See the [detailed procedures, results and limits](../docs/NETWORK_CONSIDERATIONS.md#deployment-recovery-and-ipv6-validation). These VM checks are separate from `tests/integration.sh`; they do not prove full host/cluster disaster recovery or session persistence.

### Additional authentication and boundary checks

VM checks covered the Auth caller's certificate identity, refresh-token reuse and
family invalidation, logout/old cookies, transparent UI renewal after a temporary 15-second access-token lifetime,
and the real ten-per-minute login limit and its recovery. Idle/absolute expiry are unit tests, not eight-hour VM
runs. Removing the Employee WireGuard peer blocked a fresh HTTPS connection; restoring it restored access.

Upload tests used a temporary 1 MiB limit on UI and Case Manager. Empty files and files of 1 MiB minus one byte and
exactly 1 MiB were accepted and passed integrity checks. For a file one byte over the limit,
the server returned **413**, and a request over the total body limit also returned 413. Neither left an
evidence row or stored file. Boundary, hash and concurrency checks passed. Four regression
tests cover multipart size errors.
See the [validation record](../docs/NETWORK_CONSIDERATIONS.md#authentication-sessions-and-upload-boundaries)
for the results and limits. These manual VM checks are not part of `tests/run.sh`.

### Fresh VM installation

The [setup guide](../docs/setup.md) Installation, Run and Employee CLI commands passed on seven fresh libvirt VMs with independent PKI.
The clean build passed 41 unit tests. HTTPS with/without a client certificate behaved as expected, and the Employee
CLI completed case creation, signed upload, assignment, examiner download, byte equality, integrity and audit checks.
Charlie was refused before assignment and accepted afterwards. Firefox was absent. See the
[scope and results](../docs/NETWORK_CONSIDERATIONS.md#clean-readme-installation).
The installation used the host toolchain and cached base box.
