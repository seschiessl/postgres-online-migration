mock_provider "azurerm" {}

variables {
  name                = "vnet-test"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
  address_space       = ["10.10.0.0/16"]
}

run "defaults" {
  command = plan

  assert {
    condition     = length(azurerm_subnet.this) == 0 && length(azurerm_network_security_group.this) == 0
    error_message = "Only the virtual network must be created by default."
  }

  assert {
    condition     = contains(azurerm_virtual_network.this.address_space, "10.10.0.0/16")
    error_message = "The address space must be passed through."
  }
}

run "subnets_and_network_security_groups" {
  command = plan

  variables {
    network_security_groups = {
      nsg-router = {
        security_rules = {
          AllowWireGuard = {
            priority                   = 100
            direction                  = "Inbound"
            access                     = "Allow"
            protocol                   = "Udp"
            source_port_range          = "*"
            destination_port_range     = "41641"
            source_address_prefix      = "Internet"
            destination_address_prefix = "*"
          }
        }
      }
    }
    subnets = {
      snet-router = {
        address_prefixes       = ["10.10.0.0/24"]
        network_security_group = "nsg-router"
      }
      snet-other = {
        address_prefixes  = ["10.10.1.0/24"]
        service_endpoints = ["Microsoft.Storage"]
      }
    }
  }

  assert {
    condition     = length(azurerm_subnet.this) == 2 && length(azurerm_network_security_group.this) == 1
    error_message = "Both subnets and the network security group must be created."
  }

  assert {
    condition     = alltrue([for subnet in azurerm_subnet.this : subnet.default_outbound_access_enabled == false])
    error_message = "Default outbound access must be disabled by default."
  }

  assert {
    condition     = length(azurerm_subnet_network_security_group_association.this) == 1 && contains(keys(azurerm_subnet_network_security_group_association.this), "snet-router")
    error_message = "Only the subnet that references a network security group must be associated."
  }

  assert {
    condition     = length(azurerm_network_security_group.this["nsg-router"].security_rule) == 1
    error_message = "The security rule must be created."
  }
}

run "rejects_invalid_cidr" {
  command = plan

  variables {
    address_space = ["10.10.0.0/33"]
  }

  expect_failures = [var.address_space]
}

run "rejects_unknown_network_security_group" {
  command = plan

  variables {
    subnets = {
      snet-router = {
        address_prefixes       = ["10.10.0.0/24"]
        network_security_group = "missing"
      }
    }
  }

  expect_failures = [var.subnets]
}

run "rejects_invalid_priority" {
  command = plan

  variables {
    network_security_groups = {
      nsg-router = {
        security_rules = {
          Invalid = {
            priority  = 50
            direction = "Inbound"
            access    = "Allow"
            protocol  = "Tcp"
          }
        }
      }
    }
  }

  expect_failures = [var.network_security_groups]
}
