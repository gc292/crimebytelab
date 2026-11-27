# Deployment

Instructions to install and launch are in the [project README](../README.md#installation).

| File | Purpose |
|---|---|
| [topology.yml](topology.yml) | Machines (role `app`, `database` or `router`), addresses, routes and allowed flows |
| [site.yml](site.yml) | Configures each VM |
| [tasks/](tasks) | Setup specific to applications and databases |
| [verify.yml](verify.yml) | Checks allowed and blocked connections |
| [ca/](ca) | Scripts that create the CAs and each VM's certificate (run on the host) |
| [sql/](sql) | Tables, permissions and test rows of each database |
| [templates/](templates) | Service, route, firewall, nginx and database access templates |
