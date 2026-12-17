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

data "azurerm_client_config" "current" {}

resource "azurerm_resource_group" "example" {
  name     = "rg-example-gerwestce"
  location = "germanywestcentral"
}

module "identity" {
  source = "../.."

  name                = "id-terraform-example-gerwestce-001"
  resource_group_name = azurerm_resource_group.example.name
  location            = azurerm_resource_group.example.location

  role_assignments = {
    contributor = {
      scope                = "/subscriptions/${data.azurerm_client_config.current.subscription_id}"
      role_definition_name = "Contributor"
    }
  }

  # Lets GitHub Actions of the repository sign in without a secret.
  federated_identity_credentials = {
    example-main = {
      subject = "repo:example-owner/example-repo:ref:refs/heads/main"
    }
    example-pull-request = {
      subject = "repo:example-owner/example-repo:pull_request"
    }
  }

  tags = {
    environment = "example"
  }
}

output "client_id" {
  value = module.identity.client_id
}
