# CrimeByteLab Network Considerations

Use these network constraints when implementing or deploying a service for the first lab milestone.

## Topology

The nine VMs use four isolated application networks. Keep their static addresses in [infra/topology.yml](../infra/topology.yml).

| Network | Subnet | Connected VMs |
|---|---|---|
| `external` | `10.10.10.0/24` | Employee and Employee UI |
| `ui` | `10.10.20.0/24` | Employee UI, Session Store and Internal Firewall |
| `auth` | `10.10.40.0/24` | Internal Firewall, Auth Manager and Corporate DB |
| `cases` | `10.10.50.0/24` | Internal Firewall, Case Manager, Case DB and Key Vault |

Vagrant creates the VMs, attaches the interfaces and assigns the addresses. Ansible updates packages and installs dependencies. Configure services, routes and firewall rules separately. The Employee is the only VM with a graphical desktop.

## Traffic and service bindings

- **Employee access.** The Employee UI runs both WireGuard and the Java UI server. On `external`, the UI should accept only WireGuard at `10.10.10.11:51820/UDP`. The CLI reaches `https://ui.crimebytelab.test` at `10.10.90.1:443` through the tunnel. The server requires a client certificate. Traffic received over the tunnel must stay on the UI.
- **Internal application traffic.** The UI reaches the Session Store on its own segment and reaches Auth Manager and Case Manager through the Internal Firewall. The firewall permits the UI to reach only the required service ports on the two managers. Each manager reaches its PostgreSQL server directly on its own segment. Each database restricts access to its designated caller. The Case Manager reaches the Key Vault on its segment, and the Key Vault accepts no other caller.
- **Management.** Use the hypervisor's separate network for Vagrant and Ansible SSH. Restrict management SSH to the host. Validate that the Employee cannot use that network to reach the UI or bypass the application network rules.

Use TLS between machines and give each VM that terminates TLS its own certificate. The WireGuard keys and client mTLS credentials are separate. The choice of mTLS on internal links is still open.

## Current validation

Firefox on the Employee reached the static test page at `http://10.10.90.1/` over a manually configured WireGuard tunnel. Use this as a connectivity check. The persistent tunnel setup, final firewall rules and HTTPS with mTLS are still pending. See the [infrastructure guide](../infra/README.md) for the manual commands.
