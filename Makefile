.PHONY: deps firewall verify databases servers
# Packages. Opens the firewall first, so run `make firewall` afterwards.
deps:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/site.yml

# CAs and certificates are written to pki/ (git-ignored). `make pki` needs no VMs.
.PHONY: pki ca vm-certs employee-certs signing-certs

pki: ca vm-certs signing-certs

ca:
	infra/ca/ca-init.sh

# signing certificates (Employee CA) of the test users: bob the manager and charlie the examiner.
# Each is named by the user id of the Auth server's accounts. Output: pki/employees/<id>/
signing-certs: ca
	infra/ca/issue-employee-cert.sh 22222222-2222-4222-8222-222222222222
	infra/ca/issue-employee-cert.sh 33333333-3333-4333-8333-333333333333
	@printf 'bob 22222222-2222-4222-8222-222222222222\ncharlie 33333333-3333-4333-8333-333333333333\n' > pki/employees/names.txt

# one certificate per VM in infra/topology.yml, valid for all its addresses
vm-certs: ca
	@python3 -c 'import yaml; [print(n, *m["interfaces"].values()) for n, m in yaml.safe_load(open("infra/topology.yml"))["machines"].items()]' \
	| while read -r vm_and_ips; do infra/ca/issue-vm-cert.sh $$vm_and_ips || exit 1; done

# certificate of the Employee; needs its VM running
employee-certs:
	infra/scripts/issue-certificates.sh

# each VM except the Employee gets its own files from pki/; needs the VMs running
.PHONY: distribute-certs
distribute-certs:
	@mkdir -p .vagrant
	@vagrant ssh-config > .vagrant/ansible-ssh-certs
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F .vagrant/ansible-ssh-certs" infra/certs.yml

# Default-deny firewall and routes, from the flows in infra/topology.yml.
firewall:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/firewall.yml

# Checks that allowed flows are not blocked and everything else is. All VMs must be up.
verify:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/verify.yml

# Databases, roles, tables, triggers, grants and TLS. Needs `make pki` and `make deps` first.
databases:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/databases.yml

# Certificate, database password and settings on the Java machines. Needs `make databases` first.
servers:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/servers.yml
