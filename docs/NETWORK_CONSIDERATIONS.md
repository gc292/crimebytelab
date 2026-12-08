# CrimeByteLab Network Considerations

Use these network constraints when implementing or deploying a service for the first lab milestone.

## Topology

The seven VMs use four isolated application networks. Keep their static addresses in [infra/topology.yml](../infra/topology.yml).

| Network    | Subnet          | Connected VMs                                          |
| ---------- | --------------- | ------------------------------------------------------ |
| `external` | `10.10.10.0/24` | Employee and Employee UI                               |
| `ui`       | `10.10.20.0/24` | Employee UI and Internal Firewall                      |
| `auth`     | `10.10.40.0/24` | Internal Firewall and Auth Manager                     |
| `cases`    | `10.10.50.0/24` | Internal Firewall, Case Manager, Case DB and Key Vault |

Vagrant creates the VMs, attaches the interfaces and assigns the addresses. Ansible updates packages, installs dependencies and distributes certificates. The additional database and service configuration playbooks are under review against the agreed scope. Configure routes and firewall rules separately. The Employee is the only VM with a graphical desktop.

## Traffic and service bindings

- **Employee access.** The Employee UI runs both WireGuard and the Java UI server. On `external`, the UI should accept only WireGuard at `10.10.10.11:51820/UDP`. The CLI reaches `https://ui.crimebytelab.test` at `10.10.90.1:443` through the tunnel. The server requires a client certificate. Traffic received over the tunnel must stay on the UI.
- **Internal application traffic.** The UI reaches Auth Manager and Case Manager through the Internal Firewall. The intended firewall policy permits the UI to reach only the service port (443/TCP) of the two managers. The Case Manager reaches its PostgreSQL server (5432/TCP) directly on its own segment, and its draft database configuration restricts access to that caller. Sessions and accounts are kept in memory by the Employee UI and the Auth Manager. The Case Manager reaches the Key Vault (443/TCP) on its segment, and the Key Vault accepts no other caller.
- **Management.** Use the hypervisor's separate network for Vagrant and Ansible SSH. Restrict management SSH to the host. Validate that the Employee cannot use that network to reach the UI or bypass the application network rules.

Use TLS between machines and give each VM that terminates TLS its own certificate. The WireGuard keys and client mTLS credentials are separate. Links between the applications use mutual TLS; the connection to PostgreSQL uses TLS with a password. The applications listen on loopback unless `BIND` is set to the VM address.

## Current validation

Earlier VM checks validated the path from the Employee to the Employee UI: WireGuard, then mTLS to the UI server's `/health` (see the [project README](../README.md#test)). Corporate routes and internal-firewall rules were tested on the UI, firewall, Auth and Case Manager VMs: TCP/443 reached both managers, while TCP/22 and manager-initiated connections to the UI were blocked. Filtering and forwarding survived reboot; routes were reapplied manually. The Auth local application-interface rules were also tested and survived reboot. Remaining local firewalls, management restrictions and deployment of the other services and database are pending. The other application links have only been tested on one host, with `infra/scripts/run-local.sh`. See the [infrastructure guide](../infra/README.md) for the manual WireGuard commands.
