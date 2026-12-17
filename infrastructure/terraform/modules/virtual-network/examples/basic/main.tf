terraform {
  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 5.0"
    }
  }
}

provider "azurerm" {
  features {}
}

resource "azurerm_resource_group" "example" {
  name     = "rg-example-gerwestce"
  location = "germanywestcentral"
}

module "virtual_network" {
  source = "../.."

  name                = "vnet-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
  address_space       = ["10.10.0.0/16"]

  network_security_groups = {
    nsg-router-example-gerwestce = {
      security_rules = {
        AllowTailscaleDirect = {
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
      network_security_group = "nsg-router-example-gerwestce"
    }
    snet-private-endpoints = {
      address_prefixes = ["10.10.1.0/24"]
    }
  }

  tags = {
    environment = "example"
  }
}

output "subnet_ids" {
  value = module.virtual_network.subnet_ids
}
