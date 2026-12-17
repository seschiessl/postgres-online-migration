mock_provider "azurerm" {}

variables {
  name                = "psql-test-gerwestce"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
  tenant_id           = "00000000-0000-0000-0000-000000000000"
  delegated_subnet_id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/virtualNetworks/vnet-test/subnets/snet-psql"
  private_dns_zone_id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/privateDnsZones/test.postgres.database.azure.com"
}

run "defaults_are_small_private_and_entra_only" {
  command = plan

  assert {
    condition     = azurerm_postgresql_flexible_server.this.sku_name == "B_Standard_B1ms" && azurerm_postgresql_flexible_server.this.version == "18"
    error_message = "The server must be the burstable B1ms with PostgreSQL 18 by default."
  }

  assert {
    condition     = azurerm_postgresql_flexible_server.this.public_network_access_enabled == false
    error_message = "The server must have no public endpoint."
  }

  assert {
    condition     = azurerm_postgresql_flexible_server.this.authentication[0].password_auth_enabled == false && azurerm_postgresql_flexible_server.this.authentication[0].active_directory_auth_enabled == true
    error_message = "Only Microsoft Entra authentication may be enabled, no password."
  }

  assert {
    condition     = azurerm_postgresql_flexible_server.this.backup_retention_days == 7 && azurerm_postgresql_flexible_server.this.geo_redundant_backup_enabled == false
    error_message = "The backups must be retained 7 days and not geo-redundant by default."
  }

  assert {
    condition     = azurerm_postgresql_flexible_server.this.storage_mb == 32768 && azurerm_postgresql_flexible_server.this.auto_grow_enabled == false
    error_message = "The storage must be 32 GiB without auto-grow by default."
  }

  assert {
    condition     = length(azurerm_resource_provider_registration.postgresql) == 0 && length(azurerm_postgresql_flexible_server_database.this) == 0 && length(azurerm_postgresql_flexible_server_active_directory_administrator.this) == 0
    error_message = "Nothing but the server may be created by default."
  }
}

run "administrators_databases_and_configurations" {
  command = plan

  variables {
    administrators = {
      admins = {
        object_id      = "11111111-1111-1111-1111-111111111111"
        principal_name = "Postgres admins"
        principal_type = "Group"
      }
    }
    databases      = { app = {} }
    configurations = { "azure.extensions" = "pg_trgm" }
  }

  assert {
    condition     = length(azurerm_postgresql_flexible_server_active_directory_administrator.this) == 1 && length(azurerm_postgresql_flexible_server_database.this) == 1 && length(azurerm_postgresql_flexible_server_configuration.this) == 1
    error_message = "One administrator, database and configuration per entry must be created."
  }

  assert {
    condition     = azurerm_postgresql_flexible_server_database.this["app"].charset == "UTF8"
    error_message = "A database must be UTF8 by default."
  }
}

run "resource_provider_registration" {
  command = plan

  variables {
    register_resource_provider = true
  }

  assert {
    condition     = length(azurerm_resource_provider_registration.postgresql) == 1
    error_message = "The resource provider must be registered when requested."
  }
}

run "maintenance_window" {
  command = plan

  variables {
    maintenance_window = { day_of_week = 6, start_hour = 3 }
  }

  assert {
    condition     = azurerm_postgresql_flexible_server.this.maintenance_window[0].day_of_week == 6
    error_message = "The maintenance window must be set when given."
  }
}

run "rejects_invalid_name" {
  command = plan

  variables {
    name = "Psql_Test"
  }

  expect_failures = [var.name]
}

run "rejects_backup_retention_below_seven_days" {
  command = plan

  variables {
    backup_retention_days = 0
  }

  expect_failures = [var.backup_retention_days]
}

run "rejects_unsupported_version" {
  command = plan

  variables {
    postgresql_version = "13"
  }

  expect_failures = [var.postgresql_version]
}

run "rejects_dns_zone_outside_the_service_domain" {
  command = plan

  variables {
    private_dns_zone_id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/privateDnsZones/example.com"
  }

  expect_failures = [var.private_dns_zone_id]
}

run "rejects_invalid_administrator_type" {
  command = plan

  variables {
    administrators = {
      bad = {
        object_id      = "11111111-1111-1111-1111-111111111111"
        principal_name = "x"
        principal_type = "Robot"
      }
    }
  }

  expect_failures = [var.administrators]
}
