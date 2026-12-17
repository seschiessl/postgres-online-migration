resource "azurerm_resource_provider_registration" "postgresql" {
  count = var.register_resource_provider ? 1 : 0

  name = "Microsoft.DBforPostgreSQL"
}

resource "azurerm_postgresql_flexible_server" "this" {
  name                = var.name
  resource_group_name = var.resource_group_name
  location            = var.location
  version             = var.postgresql_version
  sku_name            = var.sku_name
  zone                = var.zone
  tags                = var.tags

  storage_mb        = var.storage_mb
  storage_tier      = var.storage_tier
  auto_grow_enabled = var.auto_grow_enabled

  # Automated backups cannot be switched off, 7 days is the shortest retention. Their storage
  # is included in the price up to the size of the provisioned storage. Not geo-redundant.
  backup_retention_days        = var.backup_retention_days
  geo_redundant_backup_enabled = false

  # Private access only: the server lives in a delegated subnet and has no public endpoint.
  delegated_subnet_id           = var.delegated_subnet_id
  private_dns_zone_id           = var.private_dns_zone_id
  public_network_access_enabled = false

  # Microsoft Entra ID only: no administrator password exists, so none is stored in the state.
  authentication {
    active_directory_auth_enabled = true
    password_auth_enabled         = false
    tenant_id                     = var.tenant_id
  }

  dynamic "maintenance_window" {
    for_each = var.maintenance_window == null ? [] : [var.maintenance_window]

    content {
      day_of_week  = maintenance_window.value.day_of_week
      start_hour   = maintenance_window.value.start_hour
      start_minute = maintenance_window.value.start_minute
    }
  }

  # With zone = null Azure picks a zone when the server is created, and the provider then reads it
  # back: without this every plan would try to set the zone to null again. The zone of a single
  # node cannot be changed in place anyway, so it only counts at creation.
  lifecycle {
    ignore_changes = [zone]
  }

  depends_on = [azurerm_resource_provider_registration.postgresql]
}

resource "azurerm_postgresql_flexible_server_active_directory_administrator" "this" {
  for_each = var.administrators

  server_name         = azurerm_postgresql_flexible_server.this.name
  resource_group_name = var.resource_group_name
  tenant_id           = var.tenant_id
  object_id           = each.value.object_id
  principal_name      = each.value.principal_name
  principal_type      = each.value.principal_type
}

resource "azurerm_postgresql_flexible_server_database" "this" {
  for_each = var.databases

  name      = each.key
  server_id = azurerm_postgresql_flexible_server.this.id
  charset   = each.value.charset
  collation = each.value.collation
}

resource "azurerm_postgresql_flexible_server_configuration" "this" {
  for_each = var.configurations

  name      = each.key
  server_id = azurerm_postgresql_flexible_server.this.id
  value     = each.value
}
