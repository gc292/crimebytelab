# Deployment

One VM per application, created by Vagrant (VirtualBox) and configured by Ansible.
Requires VirtualBox, Vagrant, Ansible, Maven and JDK 21 or newer on the host.

Run from the project root:

```sh
mvn clean package                         # build the jars
vagrant up                                # create and configure all VMs
ansible-playbook infra/verify.yml         # check allowed and blocked flows (all VMs up)
```

| Task | Command |
|---|---|
| Redeploy one app after a rebuild | `vagrant provision auth-server` |
| Start only some VMs | `vagrant up auth-server auth-database` |
| Open a shell | `vagrant ssh auth-server` |
| Application logs | `vagrant ssh auth-server -c "sudo journalctl -u crimebytelab"` |
| Delete all VMs | `vagrant destroy -f` |

Machines, addresses and allowed flows are defined in [topology.yml](topology.yml).
After changing flows, run `vagrant provision`. After changing interfaces, run `vagrant reload --provision`.

Each VM also keeps Vagrant's NAT interface, used for SSH and package installation.
