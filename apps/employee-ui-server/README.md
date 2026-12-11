# Employee UI server

Entry point of the employees. It sends login requests to the Auth server and the requests of a logged-in user to the Case Manager, adding the user's access token.
The client only holds an opaque session cookie (`__Host-session`), never the tokens.

## API

| Request                          | Session      | Forwarded to                                                                                                 | Used by the [CLI](../employee-cli/README.md) command |
| -------------------------------- | ------------ | ------------------------------------------------------------------------------------------------------------ | ---------------------------------------------------- |
| `GET /health`                    | no           | answered here                                                                                                | `health`                                             |
| `POST /auth/challenge`           | no           | Auth server, `POST /challenge`                                                                               | `login` (first step: the Auth server's nonce)        |
| `POST /auth/login`               | no           | Auth server, `POST /login`                                                                                   | `login` (password and signature)                     |
| `POST /auth/logout`              | no           | answered here; also Auth server, `POST /logout`                                                              | `logout`                                             |
| `POST /cases/list`               | yes          | Case Manager, same path                                                                                      | `list-cases`                                         |
| `POST /cases/read`               | yes          | Case Manager, same path                                                                                      | `read-case`                                          |
| `POST /cases/download`           | yes          | Case Manager, same path                                                                                      | `download-evidence`                                  |
| `POST /cases/check`              | yes          | Case Manager, same path                                                                                      | `check-evidence`                                     |
| `POST /cases/evidence`           | yes          | Case Manager, same path                                                                                      | `upload-evidence`                                    |
| `POST /cases`                    | yes          | Case Manager, same path                                                                                      | `create-case` (manager)                              |
| `POST /cases/assign`             | yes          | Case Manager, same path                                                                                      | `assign-case` (manager)                              |
| `POST /cases/remove-access`      | yes          | Case Manager, same path                                                                                      | `remove-case-access` (manager)                       |
| `POST /cases/revoke-certificate` | yes          | Case Manager, same path                                                                                      | `revoke-certificate` (manager)                       |
| `POST /auth/list-accounts`       | yes, manager | Auth server, `POST /accounts/list`, with the manager's access token                                          | `list-accounts` (manager)                            |
| `POST /auth/disable-account`     | yes, manager | Auth server, `POST /accounts/disable`, with the manager's access token; the user's sessions here end at once | `disable-account` (manager)                          |
| `POST /auth/enable-account`      | yes, manager | Auth server, `POST /accounts/enable`                                                                         | `enable-account` (manager)                           |
| `POST /auth/revoke-certificate`  | yes, manager | Auth server, `POST /certificates/revoke`                                                                     | `revoke-certificate` (manager)                       |

The server forwards any `POST` to `/cases` or under it, with its body. Query strings are dropped.
Case ids go in the body, never in the URL, so they do not appear in access logs; see the [request bodies](../employee-cli/README.md#request-bodies). It answers `403` to an examiner on `/cases`, `/cases/assign` and `/cases/remove-access`. The Case Manager checks the role again.

## Responses

| Status          | When                                                           |
| --------------- | -------------------------------------------------------------- |
| `200` on login  | Body `{"userId": "...", "role": "..."}` and the session cookie |
| `204` on logout | The session is removed and the cookie cleared                  |
| `400`           | Invalid path under `/cases`                                    |
| `401`           | Login failed, or no valid session                              |
| `403`           | An examiner called a manager-only path                         |
| `429`           | More than 10 login requests from one address in a minute       |
| `502`           | An internal server is unreachable or sent an incomplete reply  |

Statuses from the Case Manager are passed on unchanged.

## Sessions

Sessions expire after 15 minutes without requests or after 8 hours. When the access token is about to expire, the next request first renews it with the refresh token (`POST /refresh` in the Auth server); if that is refused, the session ends.
They are kept in memory for now, so a restart logs everyone out.

## Settings

| Environment variable | Default                    |
| -------------------- | -------------------------- |
| `AUTH_URL`           | `https://10.10.40.11:443` |
| `CASES_URL`          | `https://10.10.50.12:443` |

## Current limitations

- The rate limit counters are kept in memory, so a restart clears them.
- The server does not serve a web page; employees use the CLI.
- A session that only expires does not revoke its refresh token, which then expires on its own.
- Evidence up to `MAX_UPLOAD_MB` (default 32 MB) is accepted, here and in the Case Manager, which must use the same value. A whole upload is held in memory, so the UI server and Case Manager VMs have 1 GB; raise the limit only with the memory.
