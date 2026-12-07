# Employee CLI

Interactive command line used by employees. It talks only to the [Employee UI server](../employee-ui-server/README.md), over mutual TLS.
See the [project README](../../README.md#employee-cli) for how to build, install and run it.

## Commands and API requests

| Command | Asks for | Request to the UI server |
|---|---|---|
| `login` | username, password | `POST /auth/login` |
| `logout` | | `POST /auth/logout` |
| `read-case` | case id | `POST /cases/read` |
| `upload-evidence` | case id, file | `POST /cases/evidence` |
| `create-case` (manager) | case number, title, requester | `POST /cases` |
| `assign-case` (manager) | case id, user id, case role | `POST /cases/assign` |
| `remove-case` (manager) | case id | `POST /cases/remove` |
| `no-cert-test` | | `GET /health` without a client certificate, which must be refused |
| `health` | | `GET /health` |
| `help` | | none |
| `exit` | | none |

There are two roles, `manager` and `examiner`. Manager commands are refused for an examiner by the CLI and by the UI server, to fail fast. The Case Manager must still enforce this from the signed token, because the CLI can be changed or bypassed.

## Request bodies

| Command | Content type | Body |
|---|---|---|
| `login` | `application/json` | `{"username": "...", "password": "..."}` |
| `read-case`, `remove-case` | `application/json` | `{"caseId": "..."}` |
| `create-case` | `application/json` | `{"number": "...", "title": "...", "requester": "..."}` |
| `assign-case` | `application/json` | `{"caseId": "...", "userId": "...", "caseRole": "lead" \| "examiner" \| "reviewer"}` |
| `upload-evidence` | `multipart/form-data` | field `caseId`, then part `file` with the file name and bytes |

Case ids and file names are sent only in request bodies, never in URLs, so they do not appear in access logs.
Each command prints the HTTP status code and the response body.
The session cookie is kept in memory, so leaving the program discards it.

## Settings

| Environment variable | Default |
|---|---|
| `SERVER_URL` | `https://ui.crimebytelab.test` |
| `TLS_DIR` (holds `keystore.p12` and `truststore.p12`) | `~/tls` |
| `KEYSTORE_PASSWORD` (the same for both stores) | asked for |

## Current limitations

- The Auth server and the Case Manager do not implement these requests yet. The `/cases` paths and field names are a proposal.
- `login` sends only the password. The challenge-response with the examiner certificate in the [design](../../docs/DESIGN.md#5-authentication) is pending.
- `assign-case` does not sign the assignment yet, as the [design](../../docs/DESIGN.md#7-authorisation-audit-evidence) requires.
- Requests time out after 10 seconds, which may be too short for large evidence files.
