terraform {
  required_version = "~> 1.0"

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

data "azurerm_client_config" "current" {}

resource "azurerm_resource_group" "example" {
  name     = "rg-example-gerwestce"
  location = "germanywestcentral"
}

resource "azurerm_virtual_network" "example" {
  name                = "vnet-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
  address_space       = ["10.20.0.0/16"]
}

# Holds nothing but the server, delegated to the service.
resource "azurerm_subnet" "postgresql" {
  name                 = "snet-postgresql"
  resource_group_name  = azurerm_resource_group.example.name
  virtual_network_name = azurerm_virtual_network.example.name
  address_prefixes     = ["10.20.1.0/28"]

  delegation {
    name = "postgresql"

    service_delegation {
      name    = "Microsoft.DBforPostgreSQL/flexibleServers"
      actions = ["Microsoft.Network/virtualNetworks/subnets/join/action"]
    }
  }
}

resource "azurerm_private_dns_zone" "postgresql" {
  name                = "example.postgres.database.azure.com"
  resource_group_name = azurerm_resource_group.example.name
}

resource "azurerm_private_dns_zone_virtual_network_link" "postgresql" {
  name                = "link-vnet-example"
  private_dns_zone_id = azurerm_private_dns_zone.postgresql.id
  virtual_network_id  = azurerm_virtual_network.example.id
}

module "postgresql" {
  source = "../.."

  name                = "psql-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
  tenant_id           = data.azurerm_client_config.current.tenant_id

  delegated_subnet_id = azurerm_subnet.postgresql.id
  private_dns_zone_id = azurerm_private_dns_zone.postgresql.id

  administrators = {
    me = {
      object_id      = data.azurerm_client_config.current.object_id
      principal_name = "admin@example.com"
      principal_type = "User"
    }
  }

  databases = { app = {} }

  # The link of the zone has to exist before the server is created.
  depends_on = [azurerm_private_dns_zone_virtual_network_link.postgresql]
}

output "fqdn" {
  value = module.postgresql.fqdn
}
