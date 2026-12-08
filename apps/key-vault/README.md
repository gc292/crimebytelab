# Key Vault

A small stand-in for a key management service such as HashiCorp Vault. It holds one key-encryption key (KEK), which the running service never returns, and wraps and unwraps data keys (DEKs) with AES-256 Key Wrap (RFC 3394). It stores no data keys: the caller keeps the wrapped form.

## API

All requests use mutual TLS. `wrap` and `unwrap` accept only the certificate of `case-manager-server`.

| Request        | Body                                   | Answer                                 |
| -------------- | -------------------------------------- | -------------------------------------- |
| `GET /health`  |                                        | status                                 |
| `POST /wrap`   | `{"dek": "<32 bytes, base64>"}`        | `{"wrappedDek": "<40 bytes, base64>"}` |
| `POST /unwrap` | `{"wrappedDek": "<40 bytes, base64>"}` | `{"dek": "<32 bytes, base64>"}`        |

`400` means a bad or altered value, `403` another caller.

## The key

`make pki` creates `pki/vms/key-vault/kek.bin` once, and `make distribute-certs` copies it to this VM only, as `/etc/crimebytelab/tls/kek.bin`. `KEK_FILE` overrides the path.
Losing or replacing the KEK makes every wrapped data key unreadable.

## Try it locally

With `infra/scripts/run-local.sh` running (the vault listens on port 9446), from the repository root:

```sh
curl --cacert pki/infra-ca/cert.pem --cert pki/vms/case-manager-server/cert.pem --key pki/vms/case-manager-server/key.pem \
  -H 'Content-Type: application/json' -d "{\"dek\": \"$(openssl rand -base64 32)\"}" https://localhost:9446/wrap
```

## Current limitations

- The Case Manager calls the vault to wrap and unwrap case keys. This integration is implemented; the real Java CLI upload/download flow has now exercised it across the VMs.
- A wrapped key is not tied to a case, so it unwraps whatever case it is stored in.
- The KEK is a file on disk, is created on the host before being copied, and there is no rotation.
- `infra/servers.yml` prepares `BIND=10.10.50.32` and `PORT=443`, but does not install the service. A non-root systemd unit is provided in `infra/config/key-vault/systemd/key-vault.service` and was manually installed for VM validation.
