mock_provider "azurerm" {}
mock_provider "tailscale" {}

variables {
  name                 = "router-test-gerwestce"
  resource_group_name  = "rg-test"
  location             = "germanywestcentral"
  subnet_id            = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/virtualNetworks/vnet-test/subnets/snet-test"
  key_vault_id         = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.KeyVault/vaults/kv-test"
  key_vault_uri        = "https://kv-test.vault.azure.net/"
  advertised_routes    = ["10.10.0.0/16"]
  tailscale_tags       = ["tag:test"]
  admin_ssh_public_key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAID0ukMc+JVTi3USY3+8Ri1y0VTGG66jLgMMhD0Ns0Tng test"
}

run "defaults" {
  command = plan

  assert {
    condition     = azurerm_linux_virtual_machine.this.name == "vm-router-test-gerwestce"
    error_message = "The VM must be named vm-<name>."
  }

  assert {
    condition     = azurerm_linux_virtual_machine.this.computer_name == "router-test-gerwestce"
    error_message = "The hostname must default to the name of the router."
  }

  assert {
    condition     = length(azurerm_public_ip.this) == 1
    error_message = "A public IP must be created by default."
  }

  assert {
    condition     = azurerm_network_interface.this.ip_forwarding_enabled
    error_message = "IP forwarding must be enabled on the network interface."
  }

  assert {
    condition     = azurerm_linux_virtual_machine.this.disable_password_authentication && azurerm_linux_virtual_machine.this.secure_boot_enabled && azurerm_linux_virtual_machine.this.vtpm_enabled
    error_message = "Password authentication must be disabled and secure boot and vTPM enabled."
  }

  assert {
    condition     = tailscale_tailnet_key.this.reusable == false && tailscale_tailnet_key.this.preauthorized == true
    error_message = "The auth key must be single-use and preauthorized."
  }

  assert {
    condition     = azurerm_role_assignment.key_vault_secrets_user.role_definition_name == "Key Vault Secrets User"
    error_message = "The VM must only get read access to secrets."
  }

  assert {
    condition     = azurerm_key_vault_secret.auth_key.name == "tailscale-auth-key"
    error_message = "The secret name must default to tailscale-auth-key."
  }
}

run "cloud_init_enrols_with_the_advertised_routes" {
  command = plan

  variables {
    advertised_routes = ["10.10.0.0/16", "10.20.0.0/16"]
    hostname          = "router-custom"
  }

  assert {
    condition     = strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "--advertise-routes='10.10.0.0/16,10.20.0.0/16'")
    error_message = "The cloud-init script must advertise all routes."
  }

  assert {
    condition     = strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "--hostname='router-custom'") && strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "--ssh")
    error_message = "The cloud-init script must use the hostname and enable Tailscale SSH by default."
  }
}

run "without_public_ip_and_ssh" {
  command = plan

  variables {
    public_ip_enabled     = false
    tailscale_ssh_enabled = false
  }

  assert {
    condition     = length(azurerm_public_ip.this) == 0
    error_message = "No public IP must be created when it is disabled."
  }

  assert {
    condition     = !strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "--ssh")
    error_message = "Tailscale SSH must not be enabled when it is disabled."
  }
}

run "rejects_tag_without_prefix" {
  command = plan

  variables {
    tailscale_tags = ["az-proto-source"]
  }

  expect_failures = [var.tailscale_tags]
}

run "rejects_invalid_route" {
  command = plan

  variables {
    advertised_routes = ["10.10.0.0/40"]
  }

  expect_failures = [var.advertised_routes]
}

run "cloud_init_installs_the_pinned_tailscale_from_apt" {
  command = plan

  variables {
    tailscale_version = "1.104.7"
  }

  assert {
    condition     = strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "- [tailscale, \"1.104.7\"]") && strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "apt-mark hold tailscale")
    error_message = "Tailscale must be installed in the pinned version and held."
  }

  assert {
    condition     = !strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "install.sh")
    error_message = "Tailscale must not be installed with a script from the internet."
  }

  assert {
    condition     = can(yamldecode(substr(base64decode(azurerm_linux_virtual_machine.this.custom_data), 13, -1))) && can(yamldecode(substr(base64decode(azurerm_linux_virtual_machine.this.custom_data), 13, -1)).apt.sources.tailscale.key)
    error_message = "The cloud-init configuration must be valid YAML with the signing key."
  }
}

run "rejects_invalid_tailscale_version" {
  command = plan

  variables {
    tailscale_version = "latest"
  }

  expect_failures = [var.tailscale_version]
}

run "dns_forwarder_and_fixed_address" {
  command = plan

  variables {
    private_ip_address    = "10.20.0.4"
    dns_forwarder_enabled = true
  }

  assert {
    condition     = azurerm_network_interface.this.ip_configuration[0].private_ip_address_allocation == "Static" && azurerm_network_interface.this.ip_configuration[0].private_ip_address == "10.20.0.4"
    error_message = "The router must get the fixed address."
  }

  assert {
    condition     = strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "listen-address=10.20.0.4") && strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "server=168.63.129.16") && strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "- dnsmasq")
    error_message = "The cloud-init script must install dnsmasq and forward to Azure's resolver on the fixed address."
  }
}

run "no_dns_forwarder_by_default" {
  command = plan

  assert {
    condition     = !strcontains(base64decode(azurerm_linux_virtual_machine.this.custom_data), "dnsmasq") && azurerm_network_interface.this.ip_configuration[0].private_ip_address_allocation == "Dynamic"
    error_message = "Without the option there is no forwarder and the address is dynamic."
  }
}

run "dns_forwarder_needs_a_fixed_address" {
  command = plan

  variables {
    dns_forwarder_enabled = true
  }

  expect_failures = [azurerm_network_interface.this]
}
