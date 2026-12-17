# A small private AKS cluster for a prototype. The API server is only reachable
# through a private endpoint in snet-aks, so kubectl needs the tailnet (the router
# advertises the whole virtual network). Sign in with Microsoft Entra ID: local
# accounts are disabled and authorization is Azure RBAC for Kubernetes.
module "aks_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-aks-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  # Attaches the nodes to the subnet and creates the private endpoint in it.
  role_assignments = {
    network = {
      scope                = module.virtual_network.subnet_ids["snet-aks"]
      role_definition_name = "Network Contributor"
    }
  }
}

# The private zone of the API server. A zone of our own below privatelink instead of the one that AKS
# creates (a new GUID per cluster): its name is a fixed domain, so the tailnet can send exactly the names of
# this cluster to the DNS forwarder of the router of this network (split DNS in tf-tailscale, dns.tf), next to
# the generic entry of PROTO SOURCE. The identity of the cluster manages the records in it.
resource "azurerm_private_dns_zone" "aks" {
  name                = "${var.tech_id}.privatelink.${replace(lower(var.location), " ", "")}.azmk8s.io"
  resource_group_name = data.azurerm_resource_group.this.name
  tags                = local.tags

  depends_on = [azurerm_resource_provider_registration.this]
}

resource "azurerm_private_dns_zone_virtual_network_link" "aks" {
  name                 = "link-${module.virtual_network.name}"
  private_dns_zone_id  = azurerm_private_dns_zone.aks.id
  virtual_network_id   = module.virtual_network.id
  registration_enabled = false
  tags                 = local.tags
}

resource "azurerm_role_assignment" "aks_private_dns" {
  scope                = azurerm_private_dns_zone.aks.id
  role_definition_name = "Private DNS Zone Contributor"
  principal_id         = module.aks_identity.principal_id
}

module "aks" {
  source = "../modules/kubernetes-cluster"

  name                = "aks-${local.suffix}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  tenant_id           = data.azurerm_client_config.current.tenant_id
  identity_id         = module.aks_identity.id
  subnet_id           = module.virtual_network.subnet_ids["snet-aks"]
  node_resource_group = "rg-aks-nodes-${local.suffix}"
  kubernetes_version  = var.aks_kubernetes_version

  # Burstable nodes that run the workloads too, between one and two of them: one while
  # nothing needs more, a second one when pods do not fit. Not highly available, on purpose.
  default_node_pool = {
    vm_size   = var.aks_vm_size
    min_count = var.aks_min_node_count
    max_count = var.aks_max_node_count
  }

  # The API server is only known by its private name, which resolves through the split
  # DNS of the tailnet (tf-tailscale, dns.tf). That works for the workstation and for
  # the runs of GitHub Actions, which was tested before switching the public name off.
  private_cluster_public_fqdn_enabled = false
  private_dns_zone                    = azurerm_private_dns_zone.aks.id

  # The Azure Key Vault provider of the Secrets Store CSI driver: a pod gets secrets of a key vault as files (and as a
  # Kubernetes Secret, if it asks for one) with the token of its own workload identity, so that no secret is in git, in a
  # script or in the state. First user: Kafka Connect of the migration experiments (argocd-proto, kafka-connect).
  key_vault_secrets_provider_enabled = true

  pod_cidr       = var.aks_pod_cidr
  service_cidr   = var.aks_service_cidr
  dns_service_ip = var.aks_dns_service_ip

  # The nodes pull their images with the identity of the kubelet, without a secret.
  container_registry_ids = var.aks_container_registry_ids

  role_assignments = {
    for name, admin in var.aks_cluster_admins : name => {
      principal_id         = admin.principal_id
      principal_type       = admin.principal_type
      role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
    }
  }

  # The workspace is created in this configuration, so whether to create the
  # diagnostic setting is stated explicitly.
  diagnostics_enabled        = true
  log_analytics_workspace_id = azurerm_log_analytics_workspace.this.id

  depends_on = [
    azurerm_resource_provider_registration.this,
    module.aks_identity,
    azurerm_private_dns_zone_virtual_network_link.aks,
    azurerm_role_assignment.aks_private_dns,
  ]
}
