data "azurerm_client_config" "current" {}

# Created by the management repository.
data "azurerm_resource_group" "this" {
  name = "rg-${local.suffix}"
}
