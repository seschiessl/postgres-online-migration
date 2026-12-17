mock_provider "azurerm" {}

variables {
  name                = "kv-test-0123abcd"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
  tenant_id           = "00000000-0000-0000-0000-000000000000"
}

run "defaults" {
  command = plan

  assert {
    condition     = azurerm_key_vault.this.rbac_authorization_enabled
    error_message = "RBAC authorization must always be enabled."
  }

  assert {
    condition     = length(azurerm_private_endpoint.this) == 0 && length(azurerm_monitor_diagnostic_setting.this) == 0
    error_message = "Optional resources must not be created by default."
  }

  assert {
    condition     = length(azurerm_key_vault.this.network_acls) == 0
    error_message = "No network ACLs must be configured by default."
  }
}

run "private_endpoint_and_diagnostics" {
  command = plan

  variables {
    public_network_access_enabled = false
    log_analytics_workspace_id    = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.OperationalInsights/workspaces/log-test"
    private_endpoint = {
      subnet_id            = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/virtualNetworks/vnet-test/subnets/snet-test"
      private_dns_zone_ids = ["/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/privateDnsZones/privatelink.vaultcore.azure.net"]
    }
  }

  assert {
    condition     = length(azurerm_private_endpoint.this) == 1 && length(azurerm_monitor_diagnostic_setting.this) == 1
    error_message = "The private endpoint and the diagnostic setting must be created."
  }

  assert {
    condition     = azurerm_private_endpoint.this[0].name == "pe-kv-test-0123abcd"
    error_message = "The private endpoint name must default to pe-<name>."
  }
}

run "network_acls_and_role_assignments" {
  command = plan

  variables {
    network_acls = {
      default_action = "Deny"
      ip_rules       = ["203.0.113.10"]
    }
    role_assignments = {
      reader = {
        principal_id         = "11111111-1111-1111-1111-111111111111"
        role_definition_name = "Key Vault Secrets User"
        principal_type       = "ServicePrincipal"
      }
    }
  }

  assert {
    condition     = length(azurerm_key_vault.this.network_acls) == 1
    error_message = "The network ACLs must be configured."
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 1
    error_message = "The role assignment must be created."
  }
}

run "rejects_invalid_name" {
  command = plan

  variables {
    name = "kv--invalid"
  }

  expect_failures = [var.name]
}

run "rejects_invalid_retention" {
  command = plan

  variables {
    soft_delete_retention_days = 3
  }

  expect_failures = [var.soft_delete_retention_days]
}

run "diagnostics_follow_the_flag" {
  command = plan

  variables {
    log_analytics_workspace_id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.OperationalInsights/workspaces/log-test"
    diagnostics_enabled        = false
  }

  assert {
    condition     = length(azurerm_monitor_diagnostic_setting.this) == 0
    error_message = "An explicit false must win over a workspace."
  }
}
