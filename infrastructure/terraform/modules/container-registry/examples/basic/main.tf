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

module "container_registry" {
  source = "../.."

  name                = "crexamplegerwestce"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location

  # The identity that pushes images, for example the pipeline of an application.
  role_assignments = {
    pusher = {
      principal_id         = data.azurerm_client_config.current.object_id
      role_definition_name = "AcrPush"
    }
  }
}

output "login_server" {
  value = module.container_registry.login_server
}
