mock_provider "azurerm" {}

variables {
  name                = "aks-test-gerwestce"
  resource_group_name = "rg-test"
  location            = "germanywestcentral"
  tenant_id           = "00000000-0000-0000-0000-000000000000"
  identity_id         = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.ManagedIdentity/userAssignedIdentities/id-test"
  subnet_id           = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/virtualNetworks/vnet-test/subnets/snet-aks"

  default_node_pool = {
    vm_size = "Standard_B2ls_v2"
  }
}

run "defaults_are_private_and_entra_only" {
  command = plan

  assert {
    condition     = azurerm_kubernetes_cluster.this.private_cluster_enabled && azurerm_kubernetes_cluster.this.local_account_disabled
    error_message = "The API server must be private and local accounts must be disabled."
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.azure_active_directory_role_based_access_control[0].azure_rbac_enabled
    error_message = "Azure RBAC for Kubernetes must be enabled."
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.network_profile[0].network_plugin_mode == "overlay" && azurerm_kubernetes_cluster.this.network_profile[0].network_data_plane == "cilium" && azurerm_kubernetes_cluster.this.network_profile[0].network_policy == "cilium"
    error_message = "The network must be Azure CNI Overlay with Cilium and network policies."
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.oidc_issuer_enabled && azurerm_kubernetes_cluster.this.workload_identity_enabled
    error_message = "The OIDC issuer and workload identity must be enabled."
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.sku_tier == "Free" && azurerm_kubernetes_cluster.this.run_command_enabled == false
    error_message = "The cluster must use the Free tier and have run command disabled by default."
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 0 && length(azurerm_role_assignment.acr_pull) == 0 && length(azurerm_monitor_diagnostic_setting.this) == 0
    error_message = "Role assignments and the diagnostic setting must not be created by default."
  }
}

run "single_node_pool_without_autoscaler" {
  command = plan

  assert {
    condition     = azurerm_kubernetes_cluster.this.default_node_pool[0].node_count == 1 && azurerm_kubernetes_cluster.this.default_node_pool[0].auto_scaling_enabled == false
    error_message = "The default pool must have one node and no autoscaler."
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.default_node_pool[0].os_sku == "AzureLinux" && azurerm_kubernetes_cluster.this.default_node_pool[0].node_public_ip_enabled == false
    error_message = "The nodes must run Azure Linux and have no public IP."
  }
}

run "autoscaler" {
  command = plan

  variables {
    default_node_pool = {
      vm_size   = "Standard_B2ls_v2"
      min_count = 1
      max_count = 2
    }
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.default_node_pool[0].auto_scaling_enabled && azurerm_kubernetes_cluster.this.default_node_pool[0].max_count == 2
    error_message = "The autoscaler must be enabled with the given limits."
  }
}

run "role_assignments_and_registries" {
  command = plan

  variables {
    role_assignments = {
      admin = {
        principal_id         = "11111111-1111-1111-1111-111111111111"
        role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
        principal_type       = "User"
      }
    }
    container_registry_ids = {
      main = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.ContainerRegistry/registries/crtest"
    }
  }

  assert {
    condition     = length(azurerm_role_assignment.this) == 1 && length(azurerm_role_assignment.acr_pull) == 1
    error_message = "One role assignment per entry and one AcrPull assignment per registry must be created."
  }

  assert {
    condition     = azurerm_role_assignment.acr_pull["main"].role_definition_name == "AcrPull"
    error_message = "The kubelet identity must be able to pull images."
  }
}

run "diagnostics_follow_the_workspace" {
  command = plan

  variables {
    log_analytics_workspace_id = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.OperationalInsights/workspaces/log-test"
  }

  assert {
    condition     = length(azurerm_monitor_diagnostic_setting.this) == 1
    error_message = "The diagnostic setting must be created when a workspace is set."
  }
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

run "public_cluster_needs_authorized_ranges" {
  command = plan

  variables {
    private_cluster_enabled = false
  }

  expect_failures = [azurerm_kubernetes_cluster.this]
}

run "public_cluster_with_authorized_ranges" {
  command = plan

  variables {
    private_cluster_enabled = false
    authorized_ip_ranges    = ["203.0.113.0/24"]
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.private_cluster_enabled == false
    error_message = "The cluster must be public when requested."
  }
}

run "rejects_patch_version" {
  command = plan

  variables {
    kubernetes_version = "1.36.5"
  }

  expect_failures = [var.kubernetes_version]
}

run "rejects_invalid_name" {
  command = plan

  variables {
    name = "-invalid name"
  }

  expect_failures = [var.name]
}

run "rejects_min_count_without_max_count" {
  command = plan

  variables {
    default_node_pool = {
      vm_size   = "Standard_B2ls_v2"
      min_count = 1
    }
  }

  expect_failures = [var.default_node_pool]
}

run "private_dns_zone_defaults_to_system" {
  command = plan

  assert {
    condition     = azurerm_kubernetes_cluster.this.private_dns_zone_id == "System"
    error_message = "AKS must manage the private DNS zone by default."
  }
}

run "private_dns_zone_none" {
  command = plan

  variables {
    private_dns_zone = "None"
  }

  assert {
    condition     = azurerm_kubernetes_cluster.this.private_dns_zone_id == "None" && azurerm_kubernetes_cluster.this.private_cluster_public_fqdn_enabled
    error_message = "Without a zone the public name of the API server must stay."
  }
}

run "private_dns_zone_none_needs_the_public_fqdn" {
  command = plan

  variables {
    private_dns_zone                    = "None"
    private_cluster_public_fqdn_enabled = false
  }

  expect_failures = [azurerm_kubernetes_cluster.this]
}

run "rejects_unknown_private_dns_zone" {
  command = plan

  variables {
    private_dns_zone = "Custom"
  }

  expect_failures = [var.private_dns_zone]
}

run "private_dns_zone_of_your_own" {
  command = plan

  variables {
    private_dns_zone = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/privateDnsZones/proto-target.privatelink.germanywestcentral.azmk8s.io"
  }

  assert {
    condition     = endswith(azurerm_kubernetes_cluster.this.private_dns_zone_id, "/privateDnsZones/proto-target.privatelink.germanywestcentral.azmk8s.io")
    error_message = "The zone of your own has to be handed to the cluster as it is."
  }
}

run "rejects_a_zone_that_is_not_below_privatelink" {
  command = plan

  variables {
    private_dns_zone = "/subscriptions/00000000-0000-0000-0000-000000000000/resourceGroups/rg-test/providers/Microsoft.Network/privateDnsZones/example.com"
  }

  expect_failures = [var.private_dns_zone]
}
