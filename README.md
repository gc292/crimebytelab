# CrimeByteLab

![Java 21](https://img.shields.io/badge/Java-21-B54A21)
![Javalin 7.3](https://img.shields.io/badge/Javalin-7.3-355C91)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-336791)

A Java system for managing digital evidence in forensic investigations.
Managers create cases and assign examiners. Examiners can retrieve evidence
for their assigned cases and verify that the downloaded files match the originals.

## How evidence moves through the system

1. A manager uploads a file through the [employee CLI](apps/employee-cli). The CLI signs the file metadata and SHA-256 digest.
2. The [Case Manager](apps/case-manager-server) checks permissions and the signature, then encrypts the file with a per-case key. PostgreSQL stores the case record and wrapped key.
3. An examiner who tries to read the case before assignment receives **HTTP 403**. Once assigned, the same session can access the case.
4. On download, the CLI checks the file size and digest against the case record.

The [walkthrough](docs/setup.md#demonstration) follows this workflow with two employees.

## Architecture

```mermaid
flowchart LR
    CLI[Employee CLI] -->|WireGuard + mTLS| UI[Employee UI server]
    UI -->|Login and tokens| Auth[Auth server]
    UI -->|Case requests| Cases[Case Manager]
    Cases --> DB[(PostgreSQL)]
    Cases -->|Wrap and unwrap keys| Vault[Key Vault]
    Cases --> Files[(Encrypted files)]
```

The [UI server](apps/employee-ui-server) holds access and refresh tokens. The
CLI receives an opaque session cookie. The [Key Vault](apps/key-vault) handles
key wrapping without receiving evidence files.

The full lab uses **seven Ubuntu VMs across four networks**. Vagrant creates
the machines, Ansible configures services, and an internal firewall controls
traffic between the UI, authentication and case networks.

## Testing

Run the 41 JUnit tests with JDK 21 or newer and Maven.

```sh
mvn test
```

The [integration suite](tests/README.md) runs the CLI, four Java services and
PostgreSQL locally. The [VM validation record](docs/NETWORK_CONSIDERATIONS.md#vm-validation)
covers the VPN, firewall rules and service recovery separately.

## Scope and documentation

Each service runs on a single VM, the vault
stores its wrapping key in a file, and case titles and filenames remain in plaintext.

- [Local setup](docs/setup.md#local-test-without-vms) and [full VM deployment](docs/setup.md#installation)
- [Authentication, signed actions and encryption](docs/SECURITY_FEATURES.md)
- [Network topology and traffic rules](docs/NETWORK_CONSIDERATIONS.md)
- [Project report and design decisions](REPORT.md)
