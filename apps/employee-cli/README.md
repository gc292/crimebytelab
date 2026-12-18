# Employee CLI

Interactive command line used by employees. It talks only to the [Employee UI server](../employee-ui-server/README.md), over mutual TLS.
See the [project README](../../README.md#employee-cli) for how to build, install and run it.

## Commands and API requests

| Command                        | Asks for                                                               | Request to the UI server                                                                                                                                                                                                          |
| ------------------------------ | ---------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `login`                        | username, password (and the password of the signing key, unless given) | `POST /auth/challenge`, then `POST /auth/login` with the password and a signature                                                                                                                                                 |
| `logout`                       |                                                                        | `POST /auth/logout`                                                                                                                                                                                                               |
| `list-cases`                   |                                                                        | `POST /cases/list`, answering `{"cases": ["<case number>", ...]}`: those not closed, all for a manager, else the assigned ones                                                                                                    |
| `read-case`                    | case number                                                            | `POST /cases/read`; managers also get `assignments`: who has or had access (user ids; `list-accounts` gives the names)                                                                                                            |
| `upload-evidence`              | case number, file, SHA-256 (filled in by the CLI), `yes` to confirm it | `POST /cases/evidence`                                                                                                                                                                                                            |
| `download-evidence`            | case number, evidence id, file to save                                 | `POST /cases/read` (to learn the recorded hash and size), then `POST /cases/download`; the CLI signs an `evidence_download` statement, checks the bytes against the recorded hash and size and writes the file only if they match |
| `check-evidence`               | case number, evidence id                                               | `POST /cases/check`, answering whether the stored file still matches its record                                                                                                                                                   |
| `create-case` (manager)        | title, requester (the case number is issued by the server)                                         | `POST /cases`                                                                                                                                                                                                                     |
| `assign-case` (manager)        | case number, user id                                                   | `POST /cases/assign`                                                                                                                                                                                                              |
| `remove-case-access` (manager) | case number, user id                                                   | `POST /cases/remove-access`                                                                                                                                                                                                       |
| `audit-log` (manager)          | how many entries, case number (both optional)                          | `POST /cases/audit`: the latest audit entries, newest first, and whether the log's hash chain is intact                                                                                                                         |
| `list-accounts` (manager)      |                                                                        | `POST /auth/list-accounts`: every account, its role, whether it is disabled, and the serials of the certificates it logged in with (what `revoke-certificate` asks for)                                                                                                                                                   |
| `disable-account` (manager)    | user id                                                                | `POST /auth/disable-account`                                                                                                                                                                                                      |
| `enable-account` (manager)     | user id                                                                | `POST /auth/enable-account`                                                                                                                                                                                                       |
| `revoke-certificate` (manager) | serial number (hex), reason                                            | `POST /auth/revoke-certificate` and `POST /cases/revoke-certificate`                                                                                                                                                              |
| `no-cert-test`                 |                                                                        | Connects twice, with and without the machine's client certificate, and shows what each side proved; the server must serve the first and refuse the second                                                                                                                                                                 |
| `health`                       |                                                                        | `GET /health`                                                                                                                                                                                                                     |
| `clear`                        |                                                                        | none                                                                                                                                                                                                                              |
| `help`                         |                                                                        | none                                                                                                                                                                                                                              |
| `exit`                         |                                                                        | none                                                                                                                                                                                                                              |

There are two roles, `manager` and `examiner`. `help` lists the manager commands only to a logged-in manager. Manager commands are refused for an examiner by the CLI and by the UI server, to fail fast. The Case Manager enforces this again from the signed token, because the CLI can be changed or bypassed.

## Request bodies

| Command                             | Content type          | Body                                                                                                                                                         |
| ----------------------------------- | --------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `login` (challenge)                 | `application/json`    | `{"username": "..."}`                                                                                                                                        |
| `login`                             | `application/json`    | `{"username", "password", "serverNonce", "statement", "signature", "certificate"}`                                                            |
| `disable-account`, `enable-account` | `application/json`    | `{"userId": "...", "statement", "signature", "certificate"}`                                                                                                 |
| `revoke-certificate`                | `application/json`    | `{"serial": "...", "reason": "...", "statement", "signature", "certificate"}` (the reason only to the Case Manager); sent twice, each with its own signature |
| `read-case`                         | `application/json`    | `{"caseId": "..."}`                                                                                                                                          |
| `download-evidence`                 | `application/json`    | `{"caseId": "...", "evidenceId": "...", "statement", "signature", "certificate"}`; answers the file's bytes                                                  |
| `check-evidence`                    | `application/json`    | `{"caseId": "...", "evidenceId": "..."}` (not signed: it changes nothing and releases nothing)                                                               |
| `remove-case-access`                | `application/json`    | `{"caseId": "...", "userId": "..."}`                                                                                                                         |
| `create-case`                       | `application/json`    | `{"title": "...", "requester": "..."}` (the answer has `caseId`, the number issued)                                                                                                      |
| `assign-case`                       | `application/json`    | `{"caseId": "...", "userId": "..."}`                                                                                                                         |
| `upload-evidence`                   | `multipart/form-data` | fields `caseId` and `sha256` (computed by the CLI and confirmed by the user), then part `file` with the file name and bytes                                  |

`caseId` is the case number, such as `CBL-TEST-001`; `userId` is the UUID shown at login.
Case ids and file names are sent only in request bodies, never in URLs, so they do not appear in access logs.
Each command prints the HTTP status code and the response body.
The session cookie is kept in memory, so leaving the program discards it.

## Settings

| Environment variable                                  | Default                        |
| ----------------------------------------------------- | ------------------------------ |
| `SERVER_URL`                                          | `https://ui.crimebytelab.test` |
| `TLS_DIR` (holds `keystore.p12` and `truststore.p12`) | `~/tls`                        |
| `KEYSTORE_PASSWORD` (the same for both stores)        | asked for                      |

## Signed actions

The login, `assign-case`, `remove-case-access`, `upload-evidence`, `download-evidence`, `disable-account`, `enable-account` and `revoke-certificate` are signed with the user's own key, and the servers refuse them without a valid signature. The Auth server issues a single-use nonce. The CLI signs a login statement containing the server name, that nonce, the signer ID and a timestamp. It sends the signed statement and signing certificate with the username and password. The key is in a PKCS12 file made by `make pki` (`pki/employees/<user id>/signing.p12`, with its password in `signing.env`).

| Environment variable | Default                                                                                                                                                                              |
| -------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `SIGNING_P12`        | `~/signing.p12`                                                                                                                                                                      |
| `SIGNING_PASSWORD`   | asked for the first time a signature is needed                                                                                                                                       |
| `SIGNING_DIR`        | for a test on one machine: a folder as in `pki/employees` (one sub-folder per user id, and `names.txt` saying which user name has which id); the key of the user who logs in is used |

The request carries, besides its fields, `statement`, `signature` and `certificate` (base64). The key must belong to the logged-in user, or the CLI refuses to sign. See the [signed upload example](../../REPORT.md#24-custom-cryptographic-protocol-d4) and [security checks](../../docs/SECURITY_FEATURES.md).

## Limitations

- Evidence over `MAX_UPLOAD_MB` (default 32 MB, set on the servers) is refused. An upload may take up to 5 minutes before the CLI gives up.
- The Case Manager cannot check that an assigned user id exists, because accounts are in the Auth server.
- A request that is not an upload times out after 10 seconds.
