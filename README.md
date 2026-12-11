# T58 CrimeByteLab Project Read Me

## Contents

This repository contains documentation and source code for the _Network and Computer Security (SIRS)_ project.

See [REPORT](REPORT.md) for design and prototype descriptions.\
This README explains how to install, run, and demonstrate the prototype.

_(adapt all of the following to your project)_

## Repository layout

- [apps/](apps/) contains the Employee UI, Auth Manager, Case Manager, Key Vault and shared Java code.
- [infra/](infra/) contains the network topology, Ansible inventory and dependencies, certificate tools and database SQL.
- [docs/](docs/) contains the design decisions and [network considerations](docs/NETWORK_CONSIDERATIONS.md).
- Run Vagrant, Make and Maven from the repository root.

## Installation

The lab defines seven Ubuntu VMs across four isolated networks, using KVM/libvirt or VirtualBox.
Vagrant creates the VMs and assigns their network interfaces and static IPs.
Run commands from the project root.

### Requirements

- Linux host with KVM/libvirt and the `vagrant-libvirt` plugin, or VirtualBox
- Maven and JDK 21 or newer (`keytool` is used to build the Java truststores)
- OpenSSL 1.1.1 or newer
- Python 3 with PyYAML (used by `make pki`)
- Vagrant, Ansible and Make
- 6 GiB of guest RAM (2 GiB for Employee, 1 GiB each for UI and Case Manager, 512 MiB for each of the other four VMs), plus hypervisor overhead

On Ubuntu, Vagrant is installed from [HashiCorp's repository](https://developer.hashicorp.com/vagrant/install):

```sh
wget -O - https://apt.releases.hashicorp.com/gpg | sudo gpg --dearmor -o /usr/share/keyrings/hashicorp-archive-keyring.gpg

echo "deb [arch=$(dpkg --print-architecture) signed-by=/usr/share/keyrings/hashicorp-archive-keyring.gpg] https://apt.releases.hashicorp.com $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}") main" | sudo tee /etc/apt/sources.list.d/hashicorp.list

sudo apt update && sudo apt install vagrant ansible
```

### Machines

| Machine                 | Application network addresses                                |
| ----------------------- | ------------------------------------------------------------ |
| `employee`              | external `10.10.10.10`                                       |
| `employee-ui-server`    | external `10.10.10.11`, ui `10.10.20.11`                     |
| `internal-firewall`     | ui `10.10.20.254`, auth `10.10.40.254`, cases `10.10.50.254` |
| `auth-server`           | auth `10.10.40.11`                                           |
| `case-manager-server`   | cases `10.10.50.12`                                          |
| `case-manager-database` | cases `10.10.50.22`                                          |
| `key-vault`             | cases `10.10.50.32`                                          |

All four application networks use /24. The Employee UI VM will terminate the VPN and run the Java server over the tunnel. The Employee workstation is the only VM planned to run a graphical desktop.
See the [network considerations](docs/NETWORK_CONSIDERATIONS.md) and [deployment notes](infra/README.md).

## Current state

The Java CLI was tested from the Employee VM through WireGuard and the Java UI, Auth and Case Manager services, with PostgreSQL/TLS and the Java Key Vault on their own VMs. Login, case creation, signed upload/download and integrity checks succeeded. An examiner was refused before assignment and could download the same evidence after assignment. Application-interface firewalls are configured; management-network restrictions remain pending. See the [communication matrix and validation limits](docs/NETWORK_CONSIDERATIONS.md#communication-matrix), including the bounded JWT issued-at clock tolerance and the remaining management-network restrictions.

VM validation is not yet a complete application acceptance test: account disabling, certificate revocation, refresh-token reuse and recovery after service failures still need dedicated end-to-end scenarios. The manually prepared deployment also needs reproduction on clean machines.

## Setup

The commands below are setup building blocks; they do not yet reproduce the complete manually validated seven-VM deployment automatically. See [deployment notes](infra/README.md) and the remaining clean-deployment validation.

Run these on the host, from the repository root, in this order.

1. Create and start the VMs (on a VirtualBox host, use `--provider=virtualbox`):

    ```sh
    vagrant up --provider=libvirt
    vagrant status
    ```

2. Install the packages on the VMs:

    ```sh
    make deps
    ```

3. Create the CAs (Infra CA and Employee CA) and one certificate per VM in `pki/`, which Git ignores. It also creates the key pair of the access tokens, `jwt-private.pem` and `jwt-public.pem`, in `pki/vms/auth-server/`, and the key-encryption key `kek.bin` in `pki/vms/key-vault/`. This step stays on the host and distributes nothing:

    ```sh
    make pki
    ```

4. Issue and install the certificate of the Employee. The VM generates its own key, and the host signs it with the Infra CA:

    ```sh
    make employee-certs
    ```

    Then copy to every VM except the Employee its own key, certificate and Java stores from `pki/vms/`, into `/etc/crimebytelab/tls/`. The Auth server also receives `jwt-private.pem`, the Case Manager only `jwt-public.pem`, and the Key Vault `kek.bin`:

    ```sh
    make distribute-certs
    ```

5. Generate the WireGuard keys and write `/etc/wireguard/wg0.conf` on both VMs:

    ```sh
    infra/scripts/configure-wireguard-peers.sh
    ```

6. Build the Java applications and copy each server to its VM:

    ```sh
    mvn clean package
    for vm in employee-ui-server auth-server case-manager-server key-vault; do
        vagrant upload apps/$vm/target/$vm-1.0-SNAPSHOT.jar /home/vagrant/$vm.jar $vm
    done
    ```

## Start the system

1. Start the VPN on both VMs:

    ```sh
    vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/wireguard.sh'
    vagrant ssh employee -c 'sudo bash /mnt/crimebytelab-config/wireguard.sh'
    ```

2. Install and start the Auth server, the Case Manager and the Key Vault (each also has a `firewall.sh`, and Auth and the Case Manager a `network.sh`, see [infra/README.md](infra/README.md)):

    ```sh
    for vm in auth-server case-manager-server key-vault; do
        vagrant ssh $vm -c 'sudo bash /mnt/crimebytelab-config/deploy.sh'
    done
    ```

3. Install and start the Employee UI server, then apply its firewall:

    ```sh
    vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/https.sh'
    vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/firewall.sh'
    ```

4. Prepare the Employee's browser credentials. Log in first, because the script asks for a password to protect the `.p12` file:

    ```sh
    vagrant ssh employee
    sudo bash /mnt/crimebytelab-config/https.sh
    exit
    ```

## Test

Check the tunnel. After the ping, `wg show` should list a recent handshake:

```sh
vagrant ssh employee -c 'ping -c 3 10.10.90.1'
vagrant ssh employee -c 'sudo wg show wg0'
```

Call the server with the client certificate. This should print its status:

```sh
vagrant ssh employee -c 'curl --cacert crimebytelab-infra-ca.crt --cert tls/employee.crt --key tls/employee.key https://ui.crimebytelab.test/health'
```

Call it without the client certificate. The TLS connection should fail:

```sh
vagrant ssh employee -c 'curl --cacert crimebytelab-infra-ca.crt https://ui.crimebytelab.test/health'
```

If the server does not answer, read its log with `vagrant ssh employee-ui-server -c 'sudo journalctl -u employee-ui-server'`.

## Employee CLI

The commands are `login`, `logout`, `list-cases`, `read-case` and `upload-evidence`, plus `create-case`, `assign-case` and `remove-case-access` for managers (checked by the CLI, the UI server and the Case Manager), and `help`, `health` and `exit`. The Auth server checks the password and issues the tokens; the Case Manager implements the case commands. Run `make deps VM=employee` first, so the Employee has Java 21.

Build on the host and copy the program to the Employee. The `appassembler` plug-in writes the `employee-cli` script (and `employee-cli.bat` for Windows):

```sh
mvn clean package
vagrant upload apps/employee-cli/target/appassembler /home/vagrant/employee-cli employee
```

On the Employee (`vagrant ssh employee`), once the certificates from `make employee-certs` are there, create the Java stores. Use the same password for both:

```sh
openssl pkcs12 -export -inkey tls/employee.key -in tls/employee.crt -out tls/keystore.p12
keytool -importcert -noprompt -alias infra-ca -file crimebytelab-infra-ca.crt -keystore tls/truststore.p12 -storetype PKCS12
```

Then run it, with the system started:

```sh
bash /mnt/crimebytelab-config/cli.sh
```

The script sets the environment (`TLS_DIR`, `SERVER_URL`, and `SIGNING_DIR` if `~/signing` exists), makes the two stores above if they are missing, and starts the CLI. `health` should answer `200`, which shows that mTLS worked.

To have the CLI open by itself whenever you log in to the Employee, run this once (`cli.sh --remove` undoes it). Only an interactive `vagrant ssh employee` is affected, not `vagrant ssh employee -c '...'`, and `exit` leaves the CLI in the normal shell:

```sh
vagrant ssh employee -c 'bash /mnt/crimebytelab-config/cli.sh --install'
```

## Local test without VMs

Runs the Employee CLI and the servers on the host. The Case Manager needs the PostgreSQL server programs (`sudo apt install postgresql`, or set `PGBIN`), and keeps its database and the encrypted evidence in `target/local/`. It uses mutual TLS, but not WireGuard or the firewalls.

```sh
make pki
mvn clean package
infra/scripts/run-local.sh
```

For a demonstration, `infra/scripts/run-local.sh --debug` also shows the certificates each side verifies and the sessions and cookies as they are created and revoked. The command `no-cert-test` shows a client without certificate being refused.

The access tokens are real JWTs, signed by the Auth server and verified by the Case Manager with the key pair that `make pki` creates in `pki/vms/auth-server/`. The UI server renews them with a refresh token. To see that happen quickly, set their lifetime in seconds: `TOKEN_TTL=30 infra/scripts/run-local.sh --debug`.

Log in as `bob` (manager) or `charlie` (examiner), password `test`. The accounts are in the Auth server's code ([UserStore.java](apps/auth-server/src/main/java/pt/tecnico/sirs/authserver/UserStore.java)), with only bcrypt hashes of the passwords. The database starts empty: as `bob`, use `create-case`, then `assign-case` with Charlie's user id, `33333333-3333-4333-8333-333333333333`. `mvn clean` deletes the local data.

## Key Vault

The [Key Vault](apps/key-vault/README.md) encrypts the data keys of the cases. See its README for the requests.

## Demonstration

_(Describe steps to show the project in action and highlight the security mechanisms.)_

## Additional Information

### Versioning

This project uses [SemVer](http://semver.org/) for versioning.

### License

This project is licensed under the MIT License - see the [LICENSE.txt](LICENSE.txt) for details.

_(switch to another license, or no license, as you see fit)_

---

END OF README
