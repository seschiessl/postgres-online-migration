mock_provider "azurerm" {}

variables {
  name                = "id-test-gerwestce-001"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
}

run "defaults" {
  command = plan

  assert {
    condition     = length(azurerm_resource_provider_registration.managed_identity) == 0
    error_message = "The resource provider must not be registered by default."
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 0 && length(azurerm_federated_identity_credential.this) == 0
    error_message = "Role assignments and federated credentials must not be created by default."
  }
}

run "resource_provider_registration" {
  command = plan

  variables {
    register_resource_provider = true
  }

  assert {
    condition     = length(azurerm_resource_provider_registration.managed_identity) == 1
    error_message = "The resource provider must be registered when requested."
  }
}

run "role_assignments" {
  command = plan

  variables {
    role_assignments = {
      owner = {
        scope                = "/subscriptions/00000000-0000-0000-0000-000000000000"
        role_definition_name = "Owner"
      }
      blob = {
        scope                = "/subscriptions/00000000-0000-0000-0000-000000000000"
        role_definition_name = "Storage Blob Data Contributor"
      }
    }
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 2
    error_message = "One role assignment per entry must be created."
  }

  assert {
    condition     = alltrue([for assignment in azurerm_role_assignment.this : assignment.principal_type == "ServicePrincipal"])
    error_message = "Role assignments must declare the principal type to avoid replication delays."
  }
}

run "federated_identity_credentials" {
  command = plan

  variables {
    federated_identity_credentials = {
      main = {
        subject = "repo:owner/repo:ref:refs/heads/main"
      }
      pull-request = {
        subject = "repo:owner/repo:pull_request"
      }
    }
  }

  assert {
    condition     = length(azurerm_federated_identity_credential.this) == 2
    error_message = "One federated credential per entry must be created."
  }

  assert {
    condition     = azurerm_federated_identity_credential.this["main"].issuer == "https://token.actions.githubusercontent.com"
    error_message = "The issuer must default to GitHub Actions."
  }

  assert {
    condition     = azurerm_federated_identity_credential.this["main"].audience == tolist(["api://AzureADTokenExchange"])
    error_message = "The audience must default to the Microsoft Entra token exchange."
  }
}

run "rejects_invalid_name" {
  command = plan

  variables {
    name = "-invalid name"
  }

  expect_failures = [var.name]
}
