# Created by the management repository.
data "azurerm_resource_group" "this" {
  name = "rg-${var.tech_id}-${var.location_short}"
}
