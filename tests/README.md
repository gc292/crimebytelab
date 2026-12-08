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

**End-to-end** (`tests/integration.sh`): starts PostgreSQL and the four servers (`infra/scripts/run-local.sh --serve`,
with the login rate limit raised) and drives the Employee CLI as bob (manager) and charlie (examiner): login,
signed upload, signed download, access rules, tampering (changed byte, missing file, changed record), the
`integrity_checks` and audit rows. Each run uses new case numbers, so it can be repeated.
