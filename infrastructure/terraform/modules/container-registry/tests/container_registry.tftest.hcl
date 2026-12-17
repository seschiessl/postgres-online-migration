mock_provider "azurerm" {}

variables {
  name                = "crtestgerwestce"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
}

run "defaults_are_basic_and_entra_only" {
  command = plan

  assert {
    condition     = azurerm_container_registry.this.sku == "Basic"
    error_message = "The registry must use the Basic tier by default."
  }

  assert {
    condition     = azurerm_container_registry.this.admin_enabled == false && azurerm_container_registry.this.anonymous_pull_enabled == false
    error_message = "The admin user and anonymous pull must be disabled."
  }

  assert {
    condition     = length(azurerm_resource_provider_registration.container_registry) == 0 && length(azurerm_role_assignment.this) == 0
    error_message = "The resource provider must not be registered and no role assigned by default."
  }
}

run "resource_provider_registration" {
  command = plan

  variables {
    register_resource_provider = true
  }

  assert {
    condition     = length(azurerm_resource_provider_registration.container_registry) == 1
    error_message = "The resource provider must be registered when requested."
  }
}

run "role_assignments" {
  command = plan

  variables {
    role_assignments = {
      pipeline = {
        principal_id         = "11111111-1111-1111-1111-111111111111"
        role_definition_name = "AcrPush"
        principal_type       = "ServicePrincipal"
      }
    }
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 1
    error_message = "One role assignment per entry must be created."
  }
}

run "only_premium_can_be_private" {
  command = plan

  variables {
    public_network_access_enabled = false
  }

  expect_failures = [var.public_network_access_enabled]
}

run "premium_can_be_private" {
  command = plan

  variables {
    sku                           = "Premium"
    public_network_access_enabled = false
  }

  assert {
    condition     = azurerm_container_registry.this.public_network_access_enabled == false
    error_message = "A Premium registry must be able to disable public network access."
  }
}

run "rejects_invalid_name" {
  command = plan

  variables {
    name = "cr-test"
  }

  expect_failures = [var.name]
}
