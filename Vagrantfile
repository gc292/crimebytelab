# One VM per application. Machines, networks and flows are in infra/topology.yml.
require "yaml"

topology = YAML.load_file(File.join(__dir__, "infra", "topology.yml"))

Vagrant.configure("2") do |config|
  config.vm.box = topology["box"]
  # the jars are copied by Ansible, so the VMs don't need the project folder
  config.vm.synced_folder ".", "/vagrant", disabled: true

  topology["machines"].each do |name, machine|
    config.vm.define name do |node|
      node.vm.hostname = name

      machine["interfaces"].each do |network, ip|
        node.vm.network "private_network", ip: ip, netmask: "255.255.255.0",
                        virtualbox__intnet: "cbl-#{network}"
      end

      node.vm.provider "virtualbox" do |vb|
        vb.name = "cbl-#{name}"
        vb.memory = topology["memory_mb"]
        vb.cpus = 1
        vb.linked_clone = true
      end

      node.vm.provision "ansible" do |ansible|
        ansible.compatibility_mode = "2.0"
        ansible.playbook = "infra/site.yml"
        ansible.limit = name
      end
    end
  end
end
