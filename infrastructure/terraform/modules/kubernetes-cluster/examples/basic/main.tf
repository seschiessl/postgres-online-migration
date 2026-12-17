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
  address_space       = ["10.10.0.0/16"]
}

resource "azurerm_subnet" "aks" {
  name                 = "snet-aks"
  resource_group_name  = azurerm_resource_group.example.name
  virtual_network_name = azurerm_virtual_network.example.name
  address_prefixes     = ["10.10.1.0/24"]
}

resource "azurerm_user_assigned_identity" "cluster" {
  name                = "id-aks-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
}

# The cluster identity attaches the nodes to the subnet and creates the private endpoint.
resource "azurerm_role_assignment" "network" {
  scope                = azurerm_subnet.aks.id
  role_definition_name = "Network Contributor"
  principal_id         = azurerm_user_assigned_identity.cluster.principal_id
  principal_type       = "ServicePrincipal"
}

module "kubernetes_cluster" {
  source = "../.."

  name                = "aks-example-gerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location
  tenant_id           = data.azurerm_client_config.current.tenant_id
  identity_id         = azurerm_user_assigned_identity.cluster.id
  subnet_id           = azurerm_subnet.aks.id

  default_node_pool = {
    vm_size = "Standard_B2ls_v2"
  }

  role_assignments = {
    admin = {
      principal_id         = data.azurerm_client_config.current.object_id
      role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
    }
  }

  depends_on = [azurerm_role_assignment.network]
}
