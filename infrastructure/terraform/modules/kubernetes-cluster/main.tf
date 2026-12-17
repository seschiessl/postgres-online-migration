locals {
  # A cluster always has a kubelet identity. The fallback (the nil UUID) is only ever
  # used in a mocked plan, where the computed block has no value. The API rejects it
  # as an unknown principal if it ever reached an apply.
  kubelet_object_id = try(azurerm_kubernetes_cluster.this.kubelet_identity[0].object_id, "00000000-0000-0000-0000-000000000000")

  diagnostics_enabled = var.diagnostics_enabled != null ? var.diagnostics_enabled : var.log_analytics_workspace_id != null
  autoscaling_enabled = var.default_node_pool.min_count != null

  maintenance_window = {
    frequency   = "Weekly"
    interval    = 1
    duration    = var.maintenance_window.duration
    day_of_week = var.maintenance_window.day_of_week
    start_time  = var.maintenance_window.start_time
    utc_offset  = var.maintenance_window.utc_offset
  }
}

resource "azurerm_kubernetes_cluster" "this" {
  name                = var.name
  resource_group_name = var.resource_group_name
  location            = var.location
  tags                = var.tags

  dns_prefix          = coalesce(var.dns_prefix, var.name)
  kubernetes_version  = var.kubernetes_version
  sku_tier            = var.sku_tier
  node_resource_group = var.node_resource_group

  # Access: private API server, Microsoft Entra ID only, Azure RBAC for Kubernetes.
  private_cluster_enabled             = var.private_cluster_enabled
  private_cluster_public_fqdn_enabled = var.private_cluster_enabled ? var.private_cluster_public_fqdn_enabled : null
  private_dns_zone_id                 = var.private_cluster_enabled ? var.private_dns_zone : null
  local_account_disabled              = true
  run_command_enabled                 = var.run_command_enabled

  azure_active_directory_role_based_access_control {
    azure_rbac_enabled     = true
    tenant_id              = var.tenant_id
    admin_group_object_ids = var.admin_group_object_ids
  }

  dynamic "api_server_access_profile" {
    for_each = !var.private_cluster_enabled ? [1] : []

    content {
      authorized_ip_ranges = var.authorized_ip_ranges
    }
  }

  # Pods authenticate to Azure with their own identity instead of a secret.
  oidc_issuer_enabled       = true
  workload_identity_enabled = true

  image_cleaner_enabled        = true
  image_cleaner_interval_hours = 48

  automatic_upgrade_channel = var.automatic_upgrade_channel
  node_os_upgrade_channel   = var.node_os_upgrade_channel

  maintenance_window_auto_upgrade {
    frequency   = local.maintenance_window.frequency
    interval    = local.maintenance_window.interval
    duration    = local.maintenance_window.duration
    day_of_week = local.maintenance_window.day_of_week
    start_time  = local.maintenance_window.start_time
    utc_offset  = local.maintenance_window.utc_offset
  }

  maintenance_window_node_os {
    frequency   = local.maintenance_window.frequency
    interval    = local.maintenance_window.interval
    duration    = local.maintenance_window.duration
    day_of_week = local.maintenance_window.day_of_week
    start_time  = local.maintenance_window.start_time
    utc_offset  = local.maintenance_window.utc_offset
  }

  identity {
    type         = "UserAssigned"
    identity_ids = [var.identity_id]
  }

  default_node_pool {
    name                         = var.default_node_pool.name
    vm_size                      = var.default_node_pool.vm_size
    vnet_subnet_id               = var.subnet_id
    node_count                   = local.autoscaling_enabled ? null : var.default_node_pool.node_count
    auto_scaling_enabled         = local.autoscaling_enabled
    min_count                    = var.default_node_pool.min_count
    max_count                    = var.default_node_pool.max_count
    os_sku                       = var.default_node_pool.os_sku
    os_disk_size_gb              = var.default_node_pool.os_disk_size_gb
    os_disk_type                 = var.default_node_pool.os_disk_type
    max_pods                     = var.default_node_pool.max_pods
    zones                        = var.default_node_pool.zones
    only_critical_addons_enabled = var.default_node_pool.only_critical_addons_enabled
    temporary_name_for_rotation  = var.default_node_pool.temporary_name_for_rotation
    node_public_ip_enabled       = false
    tags                         = var.tags

    upgrade_settings {
      max_surge = var.default_node_pool.max_surge
    }
  }

  # Azure CNI Overlay: only the nodes use addresses of the virtual network. Cilium
  # is the data plane and enforces Kubernetes network policies.
  network_profile {
    network_plugin      = "azure"
    network_plugin_mode = "overlay"
    network_data_plane  = "cilium"
    network_policy      = "cilium"
    load_balancer_sku   = "standard"
    outbound_type       = var.outbound_type
    pod_cidr            = var.pod_cidr
    service_cidr        = var.service_cidr
    dns_service_ip      = var.dns_service_ip
  }

  # The node pool is declared above and sized by hand. Node auto-provisioning
  # (Karpenter) would add and choose VMs on its own.
  node_provisioning_profile {
    mode               = "Manual"
    default_node_pools = "None"
  }

  dynamic "key_vault_secrets_provider" {
    for_each = var.key_vault_secrets_provider_enabled ? [1] : []

    content {
      secret_rotation_enabled = true
    }
  }

  lifecycle {
    precondition {
      condition     = var.private_cluster_enabled || length(var.authorized_ip_ranges) > 0
      error_message = "A public API server needs authorized_ip_ranges. Use a private cluster or list the ranges that may reach it."
    }

    precondition {
      condition     = var.private_dns_zone != "None" || !var.private_cluster_enabled || var.private_cluster_public_fqdn_enabled
      error_message = "Without a private DNS zone the API server is only known by its public name, so private_cluster_public_fqdn_enabled has to stay true."
    }

    precondition {
      condition     = var.diagnostics_enabled != true || var.log_analytics_workspace_id != null
      error_message = "diagnostics_enabled needs log_analytics_workspace_id."
    }
  }
}

resource "azurerm_role_assignment" "this" {
  for_each = var.role_assignments

  scope                = azurerm_kubernetes_cluster.this.id
  role_definition_name = each.value.role_definition_name
  principal_id         = each.value.principal_id
  principal_type       = each.value.principal_type
}

# The kubelet identity pulls images from the registries without a secret.
resource "azurerm_role_assignment" "acr_pull" {
  for_each = var.container_registry_ids

  scope                = each.value
  role_definition_name = "AcrPull"
  principal_id         = local.kubelet_object_id
  principal_type       = "ServicePrincipal"
}

resource "azurerm_monitor_diagnostic_setting" "this" {
  count = local.diagnostics_enabled ? 1 : 0

  name                       = "diag-${var.name}"
  target_resource_id         = azurerm_kubernetes_cluster.this.id
  log_analytics_workspace_id = var.log_analytics_workspace_id

  enabled_log {
    category = "kube-audit-admin"
  }

  enabled_log {
    category = "guard"
  }
}
