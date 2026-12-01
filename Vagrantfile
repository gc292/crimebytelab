# Machines and networks are defined in infra/topology.yml.
require "yaml"

topology = YAML.load_file(File.join(__dir__, "infra", "topology.yml"))

Vagrant.configure("2") do |config|
  config.vm.box = topology["box"]
  config.vm.synced_folder ".", "/vagrant", disabled: true

  topology["machines"].each do |name, machine|
    config.vm.define name do |node|
      node.vm.hostname = name
      config_path = File.join("infra", "config", name)
      has_machine_config = File.directory?(File.join(__dir__, config_path))

      node.vm.provider "virtualbox" do |vb, override|
        vb.name = "cbl-#{name}"
        vb.memory = machine.fetch("memory_mb", topology["memory_mb"])
        vb.cpus = machine.fetch("cpus", 1)
        vb.linked_clone = true
        # Resync the guest clock from the host when it drifts by more than 10 s (the default
        # is 20 minutes). Nonce expiry, token expiry and certificate validity are checked
        # against each VM's own clock, and the firewall leaves no way to reach an NTP server.
        # Read when the VM boots.
        vb.customize ["guestproperty", "set", :id,
                      "/VirtualBox/GuestAdd/VBoxService/--timesync-set-threshold", "10000"]

        if has_machine_config
          override.vm.synced_folder config_path, "/mnt/crimebytelab-config",
                                    type: "virtualbox", mount_options: ["ro"]
        end

        machine["interfaces"].each do |network, ip|
          override.vm.network "private_network", ip: ip, netmask: topology.fetch("networks").fetch(network),
                              virtualbox__intnet: "cbl-#{network}"
        end
      end

      node.vm.provider "libvirt" do |lv, override|
        lv.uri = "qemu:///system"
        lv.memory = machine.fetch("memory_mb", topology["memory_mb"])
        lv.cpus = machine.fetch("cpus", 1)

        if has_machine_config
          override.vm.synced_folder config_path, "/mnt/crimebytelab-config",
                                    type: "9p", readonly: true, mount_opts: "ro"
        end

        machine["interfaces"].each do |network, ip|
          override.vm.network "private_network", ip: ip, netmask: topology.fetch("networks").fetch(network),
                              libvirt__network_name: "cbl-#{network}",
                              libvirt__forward_mode: "veryisolated",
                              libvirt__dhcp_enabled: false
        end
      end
    end
  end
end
