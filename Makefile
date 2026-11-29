.PHONY: deps
deps:
	@set -eu; \
	mkdir -p .vagrant; \
	ssh_config=$$(mktemp .vagrant/ansible-ssh.XXXXXX); \
	trap 'rm -f "$$ssh_config"' EXIT; \
	vagrant ssh-config $(if $(VM),"$(VM)") > "$$ssh_config"; \
	ansible-playbook -i infra/inventory.ini --ssh-common-args="-F $$ssh_config" $(if $(VM),--limit "$(VM)") infra/site.yml
