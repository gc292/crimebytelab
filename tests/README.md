# Tests

```
tests/run.sh               unit tests, then the end-to-end test
tests/run.sh unit          unit tests only: needs nothing but Maven and a JDK (keytool makes the test CA)
tests/run.sh integration   end-to-end only: needs `make pki` and PostgreSQL (PGBIN names its folder)
```

**Unit tests** (JUnit, `mvn test`)

- `StatementVerifierTest` (common): the checks of a signed statement: signer, request match, freshness, Employee CA,
  tampering, malformed text, nonce format.
- `EvidenceStoreTest`, `EvidenceMacTest` (Case Manager): encryption round trip, tampered, truncated, moved or
  wrong-key files; the HMAC of an evidence record.

- `TokenVerifierTest` (Case Manager): fixed-clock regression for the post-login JWT rejection; accepts up to two seconds of future `iat`, rejects larger skew, and keeps expiration, `nbf`, signature, issuer, audience and required-claim checks strict.

**End-to-end** (`tests/integration.sh`): starts PostgreSQL and the four servers (`infra/scripts/run-local.sh --serve`,
with the login rate limit raised) and drives the Employee CLI as bob (manager) and charlie (examiner): login,
signed upload, signed download, access rules, tampering (changed byte, missing file, changed record), the
`integrity_checks` and audit rows. Each run uses new case numbers, so it can be repeated.

## VM workflow validation

The Java CLI was exercised from the Employee VM over WireGuard and mTLS with real UI, Auth, Case Manager, Key Vault and PostgreSQL services on their own VMs. The checked workflow covers login, case creation, signed evidence upload/download, byte equality, integrity checking, and examiner access before/after assignment. The JWT fix also passed five immediate login/list/logout cycles and explicit negative-token checks on the VMs.

These checks were performed manually; `tests/integration.sh` still starts a local stack and does not automate VM provisioning or the network matrix. See [the validation record and remaining scenarios](../docs/NETWORK_CONSIDERATIONS.md#current-validation) for results and limits.
