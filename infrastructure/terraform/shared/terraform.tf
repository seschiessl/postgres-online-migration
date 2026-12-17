terraform {
  required_version = "~> 1.0"

  backend "azurerm" {
    use_azuread_auth     = true
    resource_group_name  = "rg-shared-gerwestce"
    storage_account_name = "stshared0000000b"
    container_name       = "tfstate"
    key                  = "shared.terraform.tfstate"
  }

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 5.0"
    }
  }
}

provider "azurerm" {
  features {}
  subscription_id     = var.subscription_id
  storage_use_azuread = true
}
