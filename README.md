# T58 CrimeByteLab Project Read Me

## Contents

This repository contains documentation and source code for the *Network and Computer Security (SIRS)* project.

See [REPORT](REPORT.md) for design and prototype descriptions.  
This README explains how to install, run, and demonstrate the prototype.

*(adapt all of the following to your project)*

## Installation

The project runs in 8 virtual machines on 5 internal networks: 4 Java applications, 3 PostgreSQL databases and 1 firewall.
[Vagrant](https://developer.hashicorp.com/vagrant) creates them in VirtualBox and [Ansible](https://docs.ansible.com/) configures them.
Run all commands from the project root.

### Requirements

- Linux host with VirtualBox
- Maven and JDK 21 or newer
- Vagrant and Ansible
- About 4 GB of free RAM for all the VMs, plus overhead

On Ubuntu, Vagrant is installed from [HashiCorp's repository](https://developer.hashicorp.com/vagrant/install):

```sh
wget -O - https://apt.releases.hashicorp.com/gpg | sudo gpg --dearmor -o /usr/share/keyrings/hashicorp-archive-keyring.gpg

echo "deb [arch=$(dpkg --print-architecture) signed-by=/usr/share/keyrings/hashicorp-archive-keyring.gpg] https://apt.releases.hashicorp.com $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}") main" | sudo tee /etc/apt/sources.list.d/hashicorp.list

sudo apt update && sudo apt install vagrant ansible
```

### Machines

| Machine | Runs | Port | Networks (IP address) |
|---|---|---|---|
| `employee` | Java app | 8081 | external (192.168.10.10) |
| `employee-ui-server` | Java app | 8082 | external (192.168.10.11), ui-data (192.168.20.11), perimeter (192.168.30.11) |
| `session-database` | PostgreSQL | 5432 | ui-data (192.168.20.12) |
| `internal-firewall` | Routing and firewall rules | - | perimeter (192.168.30.254), internal-servers (192.168.40.254) |
| `auth-server` | Java app | 8085 | internal-servers (192.168.40.11), internal-data (192.168.50.11) |
| `case-manager-server` | Java app | 8086 | internal-servers (192.168.40.12), internal-data (192.168.50.12) |
| `auth-database` | PostgreSQL | 5432 | internal-data (192.168.50.21) |
| `case-manager-database` | PostgreSQL | 5432 | internal-data (192.168.50.22) |

### Databases

| Machine | Database | User | Allowed client |
|---|---|---|---|
| `session-database` | `sessions` | `employee_ui` | `employee-ui-server` |
| `auth-database` | `auth` | `auth_server` | `auth-server` |
| `case-manager-database` | `cases` | `case_manager` | `case-manager-server` |

Connections require TLS and a password. The passwords are generated on the first deployment and kept on the host in `.vagrant/secrets/`, which Git ignores.

## Run

### 1. Build the applications

```sh
mvn clean package -q
```

Each application is packaged as `<machine>/target/<machine>-1.0-SNAPSHOT.jar`.

### 2. Launch the virtual machines

```sh
vagrant up
```

The first run downloads the Ubuntu image, so it takes longer.
Each machine is configured as it starts, and Ansible should end with `failed=0`.
To start only some machines, name them: `vagrant up auth-server auth-database`.

### 3. Verify the deployment

With all machines running:

```sh
vagrant status
ansible-playbook infra/verify.yml
```

To send a request by hand, run it from inside a VM, because the host can't reach the internal networks:

```sh
vagrant ssh employee -c "curl -m 5 http://192.168.10.11:8082/health"
```

The response contains `"status":"ok"`.

### Database contents

The tables, permissions and test rows are in `infra/sql/<machine>/`: `schema.sql` and, optionally, `seed.sql`.
Ansible runs them on every provision, for example after `vagrant provision auth-database`.
To check the result:

```sh
vagrant ssh auth-database -c "sudo -u postgres psql -d auth -c '\dt'"
vagrant ssh case-manager-database -c "sudo -u postgres psql -d cases -c 'SELECT * FROM cases'"
```

`CREATE TABLE IF NOT EXISTS` doesn't change existing tables.
After changing columns, recreate the database machine with `vagrant destroy -f <machine>` and `vagrant up <machine>`.

### Vagrant commands

| Task | Command |
|---|---|
| Create and start all machines | `vagrant up` |
| Show the state of the machines | `vagrant status` |
| Open a shell on a machine | `vagrant ssh auth-server` |
| Redeploy an application after rebuilding | `vagrant provision auth-server` |
| Apply changes to the flows | `vagrant provision` |
| Apply changes to the network interfaces | `vagrant reload --provision` |
| Restart a machine | `vagrant reload auth-server` |
| Shut down, keeping the machines | `vagrant halt` |
| Delete all machines | `vagrant destroy -f` |
| Read application logs | `vagrant ssh auth-server -c "sudo journalctl -u crimebytelab"` |
| List the databases | `vagrant ssh auth-database -c "sudo -u postgres psql -l"` |
| Read database logs | `vagrant ssh auth-database -c "sudo journalctl -u postgresql@16-main"` |
| Inspect firewall rules | `vagrant ssh internal-firewall -c "sudo nft list ruleset"` |

### Networks and firewalls

Machines, addresses, routes and allowed traffic are defined in [infra/topology.yml](infra/topology.yml).
Traffic between `employee-ui-server` and the internal servers is routed through `internal-firewall`.
Every machine drops incoming traffic that isn't listed under `flows`, apart from SSH management and ping.
Each machine also keeps Vagrant's NAT interface, used for SSH and package installation.

### Troubleshooting

- `<jar> not found`: build the applications before `vagrant up` or `vagrant provision`.
- `VERR_SVM_IN_USE`: close other programs using hardware virtualisation, such as an Android emulator.
- Not enough memory: close other programs or start fewer machines.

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
