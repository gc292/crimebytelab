# Deployment

Instructions to install and launch are in the [project README](../README.md#installation).

| File | Purpose |
|---|---|
| [topology.yml](topology.yml) | Machines, addresses, routes and allowed flows |
| [site.yml](site.yml) | Configures each VM |
| [tasks/](tasks) | Setup specific to applications and databases |
| [verify.yml](verify.yml) | Checks allowed and blocked connections |
| [sql/](sql) | Tables, permissions and test rows of each database |
| [templates/](templates) | Service, route, firewall and database access templates |
