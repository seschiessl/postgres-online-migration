resource "azurerm_resource_provider_registration" "container_registry" {
  count = var.register_resource_provider ? 1 : 0

  name = "Microsoft.ContainerRegistry"
}

resource "azurerm_container_registry" "this" {
  name                = var.name
  resource_group_name = var.resource_group_name
  location            = var.location
  sku                 = var.sku
  tags                = var.tags

  # Only Microsoft Entra ID, no shared admin user, and no anonymous pull.
  admin_enabled                 = false
  anonymous_pull_enabled        = false
  public_network_access_enabled = var.public_network_access_enabled

  depends_on = [azurerm_resource_provider_registration.container_registry]
}

resource "azurerm_role_assignment" "this" {
  for_each = var.role_assignments

  scope                = azurerm_container_registry.this.id
  role_definition_name = each.value.role_definition_name
  principal_id         = each.value.principal_id
  principal_type       = each.value.principal_type
}
