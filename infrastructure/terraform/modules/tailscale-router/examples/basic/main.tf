terraform {
  required_version = "~> 1.0"

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 5.0"
    }
    tailscale = {
      source  = "tailscale/tailscale"
      version = "~> 0.29"
    }
  }
}

provider "azurerm" {
  features {}
}

# Credentials come from the environment (and optionally TAILSCALE_TAILNET): a
# personal API access token (TAILSCALE_API_KEY), an OAuth client
# (TAILSCALE_OAUTH_CLIENT_ID and TAILSCALE_OAUTH_CLIENT_SECRET) or, in GitHub
# Actions, a federated identity (TAILSCALE_OAUTH_CLIENT_ID and TAILSCALE_AUDIENCE).
provider "tailscale" {}

data "azurerm_client_config" "current" {}

resource "azurerm_resource_group" "example" {
  name     = "rg-example-gerwestce"
  location = "germanywestcentral"
}

resource "azurerm_virtual_network" "example" {
  name                = "vnet-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
  address_space       = ["10.10.0.0/16"]
}

resource "azurerm_subnet" "router" {
  name                 = "snet-router"
  resource_group_name  = azurerm_resource_group.example.name
  virtual_network_name = azurerm_virtual_network.example.name
  address_prefixes     = ["10.10.0.0/24"]
}

resource "azurerm_key_vault" "example" {
  name                       = "kv-example-0123abcd"
  resource_group_name        = azurerm_resource_group.example.name
  location                   = azurerm_resource_group.example.location
  tenant_id                  = data.azurerm_client_config.current.tenant_id
  sku_name                   = "standard"
  rbac_authorization_enabled = true
}

# The deployer writes the auth key, the router reads it.
resource "azurerm_role_assignment" "deployer" {
  scope                = azurerm_key_vault.example.id
  role_definition_name = "Key Vault Secrets Officer"
  principal_id         = data.azurerm_client_config.current.object_id
}

module "router" {
  source = "../.."

  name                = "router-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location

  subnet_id         = azurerm_subnet.router.id
  key_vault_id      = azurerm_key_vault.example.id
  key_vault_uri     = azurerm_key_vault.example.vault_uri
  advertised_routes = azurerm_virtual_network.example.address_space
  tailscale_tags    = ["tag:example"]

  admin_ssh_public_key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAID0ukMc+JVTi3USY3+8Ri1y0VTGG66jLgMMhD0Ns0Tng example"

  tags = {
    environment = "example"
  }

  depends_on = [azurerm_role_assignment.deployer]
}

output "router_public_ip" {
  value = module.router.public_ip_address
}
