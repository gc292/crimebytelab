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

## Before launching the VMs

Create the CAs and the VM certificates on the host. This needs no VMs:

```sh
make pki
```

This runs `infra/ca/ca-init.sh` (Infra CA and Examiner CA) and `infra/ca/issue-vm-cert.sh` for every VM in `infra/topology.yml`. Everything is written to `pki/`, which Git ignores. The CA keys stay on the host. Running it again keeps what already exists.

The Employee and Employee UI certificates are issued from the same Infra CA once both VMs are running:

```sh
make employee-certs
```

## Run

```sh
vagrant up --provider=libvirt
vagrant status
vagrant ssh employee-ui-server -c 'ip -br -4 addr'
```

In virt-manager, use the QEMU/KVM system connection (`qemu:///system`) to see the guests.
On a VirtualBox host, use `vagrant up --provider=virtualbox`.

Vagrant sets up the VMs and addresses. Package installation is a separate Ansible step.
VPN, forwarding, firewall rules and service configuration are pending. Guests from the old deployment may retain their previous service and firewall configuration.

Build the Java applications separately with `mvn clean package`. The JARs are written to `apps/<module>/target/`.

## Demonstration

Now that all the networks and machines are up and running, the demonstration starts with ...

*(Describe steps to show the project in action.)*

*(Highlight the security mechanisms; add outputs or screenshots when relevant.)*

```sh
$ ./demo-command
```

## Additional Information

### Versioning

This project uses [SemVer](http://semver.org/) for versioning.  

### License

This project is licensed under the MIT License - see the [LICENSE.txt](LICENSE.txt) for details.

*(switch to another license, or no license, as you see fit)*

----
END OF README
