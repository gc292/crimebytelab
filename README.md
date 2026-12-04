# T58 CrimeByteLab Project Read Me

## Contents

This repository contains documentation and source code for the *Network and Computer Security (SIRS)* project.

See [REPORT](REPORT.md) for design and prototype descriptions.  
This README explains how to install, run, and demonstrate the prototype.

*(adapt all of the following to your project)*

## Repository layout

- [apps/](apps/) contains the Employee UI, Auth Manager, Case Manager and shared Java code.
- [infra/](infra/) contains the network topology, Ansible inventory and dependencies, certificate tools and database SQL.
- [docs/](docs/) contains the design decisions and [network considerations](docs/NETWORK_CONSIDERATIONS.md).
- Run Vagrant, Make and Maven from the repository root.

## Installation

The lab defines eight Ubuntu VMs across four isolated networks, using KVM/libvirt or VirtualBox.
Vagrant creates the VMs and assigns their network interfaces and static IPs.
Run commands from the project root.

### Requirements

- Linux host with KVM/libvirt and the `vagrant-libvirt` plugin, or VirtualBox
- Maven and JDK 21 or newer (`keytool` is used to build the Java truststores)
- OpenSSL 1.1.1 or newer
- Python 3 with PyYAML (used by `make pki`)
- Vagrant, Ansible and Make
- 5 GiB of guest RAM (1.5 GiB for Employee, 512 MiB for each server), plus hypervisor overhead

On Ubuntu, Vagrant is installed from [HashiCorp's repository](https://developer.hashicorp.com/vagrant/install):

```sh
wget -O - https://apt.releases.hashicorp.com/gpg | sudo gpg --dearmor -o /usr/share/keyrings/hashicorp-archive-keyring.gpg

echo "deb [arch=$(dpkg --print-architecture) signed-by=/usr/share/keyrings/hashicorp-archive-keyring.gpg] https://apt.releases.hashicorp.com $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}") main" | sudo tee /etc/apt/sources.list.d/hashicorp.list

sudo apt update && sudo apt install vagrant ansible
```

### Machines

| Machine | Application network addresses |
|---|---|
| `employee` | external `10.10.10.10` |
| `employee-ui-server` | external `10.10.10.11`, ui `10.10.20.11` |
| `session-database` | ui `10.10.20.12` |
| `internal-firewall` | ui `10.10.20.254`, auth `10.10.40.254`, cases `10.10.50.254` |
| `auth-server` | auth `10.10.40.11` |
| `auth-database` | auth `10.10.40.21` |
| `case-manager-server` | cases `10.10.50.12` |
| `case-manager-database` | cases `10.10.50.22` |

All four application networks use /24. The Employee UI VM will terminate the VPN and serve nginx over the tunnel. The Employee workstation is the only VM planned to run a graphical desktop.
See the [network considerations](docs/NETWORK_CONSIDERATIONS.md) and [deployment notes](infra/README.md).

## Current state

Only the path from the Employee to the Employee UI works end to end: WireGuard, then nginx with mTLS serving a static test page.
Deployment of the Java applications, the databases, and the internal firewall and routing are still pending.

## Setup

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

3. Create the CAs (Infra CA and Examiner CA) and one certificate per VM in `pki/`, which Git ignores. This step stays on the host and distributes nothing:

   ```sh
   make pki
   ```

4. Issue and install the certificates of the Employee and the Employee UI. Each VM generates its own key, and the host signs it with the Infra CA:

   ```sh
   make employee-certs
   ```

   Then copy to every VM except the Employee its own key, certificate and Java stores from `pki/vms/`, into `/etc/crimebytelab/tls/`:

   ```sh
   make distribute-certs
   ```

5. Generate the WireGuard keys and write `/etc/wireguard/wg0.conf` on both VMs:

   ```sh
   infra/scripts/configure-wireguard-peers.sh
   ```

6. Copy the test page to the Employee UI:

   ```sh
   vagrant upload apps/employee-ui-server/static/index.html /tmp/index.html employee-ui-server
   vagrant ssh employee-ui-server -c 'sudo install -D -m 644 /tmp/index.html /var/www/crimebytelab/index.html'
   ```

The Java applications can be built with `mvn clean package` (JARs in `apps/<module>/target/`). They are not needed for the steps below.

## Start the system

1. Start the VPN on both VMs:

   ```sh
   vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/wireguard.sh'
   vagrant ssh employee -c 'sudo bash /mnt/crimebytelab-config/wireguard.sh'
   ```

2. Configure HTTPS on the Employee UI, then apply its firewall:

   ```sh
   vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/https.sh'
   vagrant ssh employee-ui-server -c 'sudo bash /mnt/crimebytelab-config/firewall.sh'
   ```

3. Prepare the Employee's browser credentials. Log in first, because the script asks for a password to protect the `.p12` file:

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

Request the page with the client certificate. This should print the HTML of the test page:

```sh
vagrant ssh employee -c 'curl --cacert crimebytelab-infra-ca.crt --cert tls/employee.crt --key tls/employee.key https://ui.crimebytelab.test/'
```

Request it without the client certificate. nginx should refuse with `400 No required SSL certificate was sent`:

```sh
vagrant ssh employee -c 'curl --cacert crimebytelab-infra-ca.crt https://ui.crimebytelab.test/'
```

To test in the browser, open the Employee console (in virt-manager, use the `qemu:///system` connection). In Firefox, import `/home/vagrant/crimebytelab-infra-ca.crt` as a certificate authority and `/home/vagrant/tls/employee.p12` as your certificate, then open `https://ui.crimebytelab.test/`.
If the graphical login has not started, run `vagrant ssh employee -c 'sudo systemctl start lightdm'`.

## Employee CLI

The commands are `login`, `logout`, `read-case` and `upload-evidence`, plus `create-case`, `assign-case` and `remove-case` for managers (the Case Manager enforces this, not the CLI), and `help`, `health` and `exit`. The Auth server and the Case Manager do not implement them yet. Run `make deps VM=employee` first, so the Employee has Java 21.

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
sh employee-cli/bin/employee-cli
```

For now, `health` should answer `404`: nginx serves only the static page, but receiving that answer shows that mTLS worked.

## Demonstration

*(Describe steps to show the project in action and highlight the security mechanisms.)*

## Additional Information

### Versioning

This project uses [SemVer](http://semver.org/) for versioning.  

### License

This project is licensed under the MIT License - see the [LICENSE.txt](LICENSE.txt) for details.

*(switch to another license, or no license, as you see fit)*

----
END OF README
