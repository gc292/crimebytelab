.PHONY: deps
deps:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/site.yml

# CAs and certificates are written to pki/ (git-ignored). `make pki` needs no VMs.
.PHONY: pki ca vm-certs employee-certs

pki: ca vm-certs

ca:
	infra/ca/ca-init.sh

# one certificate per VM in infra/topology.yml, valid for all its addresses
vm-certs: ca
	@python3 -c 'import yaml; [print(n, *m["interfaces"].values()) for n, m in yaml.safe_load(open("infra/topology.yml"))["machines"].items()]' \
	| while read -r vm_and_ips; do infra/ca/issue-vm-cert.sh $$vm_and_ips || exit 1; done

# certificates of the Employee and the Employee UI; needs both VMs running
employee-certs:
	infra/scripts/issue-certificates.sh

# each VM except the Employee gets its own files from pki/; needs the VMs running
.PHONY: distribute-certs
distribute-certs:
	@mkdir -p .vagrant
	@vagrant ssh-config > .vagrant/ansible-ssh-certs
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F .vagrant/ansible-ssh-certs" infra/certs.yml
