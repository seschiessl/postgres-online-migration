variable "name" {
  type        = string
  nullable    = false
  description = "Name of the AKS cluster (1-63 characters, letters, digits, hyphens and underscores, starting and ending with a letter or digit)."

  validation {
    condition     = can(regex("^[a-zA-Z0-9]([-_a-zA-Z0-9]{0,61}[a-zA-Z0-9])?$", var.name))
    error_message = "The name must be 1-63 characters of letters, digits, hyphens and underscores, and start and end with a letter or digit."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the cluster is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the cluster is created."
}

variable "tenant_id" {
  type        = string
  nullable    = false
  description = "ID of the Microsoft Entra tenant that authenticates the users of the cluster."
}

variable "identity_id" {
  type        = string
  nullable    = false
  description = "Resource ID of the user-assigned identity of the cluster. It needs the role Network Contributor on the subnet of the node pool, which has to exist before the cluster is created. The kubelet identity is created by AKS."
}

variable "subnet_id" {
  type        = string
  nullable    = false
  description = "Resource ID of the subnet of the nodes. With Azure CNI Overlay only the nodes get an address from it. It must be large enough for the nodes and for the surge nodes of an upgrade."
}

variable "kubernetes_version" {
  type        = string
  default     = "1.36"
  nullable    = false
  description = "Minor version of Kubernetes, for example \"1.36\". The patch version is chosen by AKS and kept current by automatic_upgrade_channel. Moving to the next minor version is a deliberate change of this value."

  validation {
    condition     = can(regex("^[0-9]+\\.[0-9]+$", var.kubernetes_version))
    error_message = "The version must be a minor version like 1.36, without the patch version."
  }
}

variable "sku_tier" {
  type        = string
  default     = "Free"
  nullable    = false
  description = "Pricing tier of the control plane. \"Free\" has no cost and no SLA, \"Standard\" has an uptime SLA."

  validation {
    condition     = contains(["Free", "Standard"], var.sku_tier)
    error_message = "The tier must be \"Free\" or \"Standard\"."
  }
}

variable "dns_prefix" {
  type        = string
  default     = null
  description = "DNS prefix of the API server. Defaults to the name of the cluster."
}

variable "node_resource_group" {
  type        = string
  default     = null
  description = "Name of the resource group that AKS creates for the nodes, the load balancer and the disks. If null, AKS names it MC_<resource group>_<name>_<location>."
}

variable "default_node_pool" {
  type = object({
    vm_size                      = string
    name                         = optional(string, "system")
    node_count                   = optional(number, 1)
    min_count                    = optional(number)
    max_count                    = optional(number)
    os_sku                       = optional(string, "AzureLinux")
    os_disk_size_gb              = optional(number, 32)
    os_disk_type                 = optional(string, "Managed")
    max_pods                     = optional(number, 110)
    zones                        = optional(set(string))
    only_critical_addons_enabled = optional(bool, false)
    max_surge                    = optional(string, "10%")
    temporary_name_for_rotation  = optional(string, "systemtmp")
  })
  nullable    = false
  description = "The only node pool of the cluster. AKS needs a system pool. With only_critical_addons_enabled = false, workloads run on it too, which is what a single-node prototype needs. Set min_count and max_count to enable the cluster autoscaler, node_count is then ignored. Resizing the VM replaces the pool through temporary_name_for_rotation."

  validation {
    condition     = (var.default_node_pool.min_count == null) == (var.default_node_pool.max_count == null)
    error_message = "min_count and max_count must be set together."
  }

  validation {
    condition     = contains(["AzureLinux", "Ubuntu"], var.default_node_pool.os_sku)
    error_message = "The os_sku must be \"AzureLinux\" or \"Ubuntu\"."
  }

  validation {
    condition     = contains(["Managed", "Ephemeral"], var.default_node_pool.os_disk_type)
    error_message = "The os_disk_type must be \"Managed\" or \"Ephemeral\"."
  }
}

variable "pod_cidr" {
  type        = string
  default     = "10.244.0.0/16"
  nullable    = false
  description = "Address range of the pods (Azure CNI Overlay). It is not part of the virtual network and must not overlap with it, with a peered or connected network or with the service range. Each node takes a /24 from it."

  validation {
    condition     = can(cidrhost(var.pod_cidr, 0))
    error_message = "The pod_cidr must be a valid CIDR range."
  }
}

variable "service_cidr" {
  type        = string
  default     = "10.245.0.0/16"
  nullable    = false
  description = "Address range of the Kubernetes services. It must not overlap with the virtual network, the pods or a connected network."

  validation {
    condition     = can(cidrhost(var.service_cidr, 0))
    error_message = "The service_cidr must be a valid CIDR range."
  }
}

variable "dns_service_ip" {
  type        = string
  default     = "10.245.0.10"
  nullable    = false
  description = "IP address of the cluster DNS service. It is inside service_cidr and not the first address of it."
}

variable "outbound_type" {
  type        = string
  default     = "loadBalancer"
  nullable    = false
  description = "How the nodes reach the internet: \"loadBalancer\" (a Standard Load Balancer and a public IP created by AKS) or \"userAssignedNATGateway\" (a NAT gateway on the subnet that the caller creates)."

  validation {
    condition     = contains(["loadBalancer", "userAssignedNATGateway"], var.outbound_type)
    error_message = "The outbound_type must be \"loadBalancer\" or \"userAssignedNATGateway\"."
  }
}

variable "private_cluster_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether the API server is only reachable through a private endpoint in the subnet of the nodes. The private endpoint is billed. You need a network path to the subnet to use kubectl, for example a VPN or a Tailscale subnet router."
}

variable "private_cluster_public_fqdn_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether a public DNS name that resolves to the private IP of the API server exists next to the private one. It does not open a public endpoint, but lets clients that do not use the private DNS zone resolve the API server. Only used for private clusters."
}

variable "private_dns_zone" {
  type        = string
  default     = "System"
  nullable    = false
  description = "Private DNS zone of a private cluster: \"System\" (AKS creates a zone in the node resource group; `az aks get-credentials` then writes the private name, which only resolves inside the virtual network, into the kubeconfig, unless it is run with --public-fqdn), \"None\" (no zone; the API server only has its public DNS name, which resolves to the private IP, so a plain `az aks get-credentials` works from any client that can route to it) or the resource ID of a private DNS zone of your own. \"None\" needs private_cluster_public_fqdn_enabled. A zone of your own has to be named privatelink.<region>.azmk8s.io or <subzone>.privatelink.<region>.azmk8s.io, and the identity of the cluster needs the role Private DNS Zone Contributor on it (and the zone has to be linked to the virtual network of the cluster). Its name is a fixed domain, so a tailnet can send exactly the names of this cluster to the right name server (split DNS). Changing it replaces the cluster."

  validation {
    condition     = contains(["System", "None"], var.private_dns_zone) || can(regex("(?i)^/subscriptions/[^/]+/resourceGroups/[^/]+/providers/Microsoft\\.Network/privateDnsZones/([^/]+\\.)?privatelink\\.[a-z0-9]+\\.azmk8s\\.io$", var.private_dns_zone))
    error_message = "The private_dns_zone must be \"System\", \"None\" or the resource ID of a private DNS zone named privatelink.<region>.azmk8s.io or <subzone>.privatelink.<region>.azmk8s.io."
  }
}

variable "authorized_ip_ranges" {
  type        = set(string)
  default     = []
  nullable    = false
  description = "IP ranges that may reach a public API server. Required if private_cluster_enabled is false, ignored for private clusters."
}

variable "admin_group_object_ids" {
  type        = set(string)
  default     = []
  nullable    = false
  description = "Object IDs of Microsoft Entra groups that are cluster admins. Not needed with Azure RBAC for Kubernetes, which is always on: grant the roles of Azure Kubernetes Service RBAC with role_assignments instead."
}

variable "role_assignments" {
  type = map(object({
    principal_id         = string
    role_definition_name = string
    principal_type       = optional(string)
  }))
  default     = {}
  nullable    = false
  description = "Role assignments on the cluster, keyed by an arbitrary static name. Use the roles of Azure RBAC for Kubernetes (\"Azure Kubernetes Service RBAC Cluster Admin\", \"... Admin\", \"... Writer\", \"... Reader\") and \"Azure Kubernetes Service Cluster User Role\" to fetch the kubeconfig."
}

variable "container_registry_ids" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Resource IDs of container registries, keyed by an arbitrary static name. The kubelet identity of the cluster gets the role AcrPull on each of them, so that nodes pull images without a secret."
}

variable "automatic_upgrade_channel" {
  type        = string
  default     = "patch"
  nullable    = false
  description = "Channel of the automatic Kubernetes upgrade: \"patch\" (latest patch of the minor version in kubernetes_version), \"stable\", \"rapid\", \"node-image\" or \"none\"."

  validation {
    condition     = contains(["patch", "stable", "rapid", "node-image", "none"], var.automatic_upgrade_channel)
    error_message = "The channel must be one of \"patch\", \"stable\", \"rapid\", \"node-image\" or \"none\"."
  }
}

variable "node_os_upgrade_channel" {
  type        = string
  default     = "NodeImage"
  nullable    = false
  description = "Channel of the node OS upgrade: \"NodeImage\" (the weekly node image), \"SecurityPatch\", \"Unmanaged\" or \"None\"."

  validation {
    condition     = contains(["NodeImage", "SecurityPatch", "Unmanaged", "None"], var.node_os_upgrade_channel)
    error_message = "The channel must be one of \"NodeImage\", \"SecurityPatch\", \"Unmanaged\" or \"None\"."
  }
}

variable "maintenance_window" {
  type = object({
    day_of_week = optional(string, "Sunday")
    start_time  = optional(string, "02:00")
    utc_offset  = optional(string, "+00:00")
    duration    = optional(number, 4)
  })
  default     = {}
  nullable    = false
  description = "Weekly window in which automatic Kubernetes and node image upgrades may run."
}

variable "run_command_enabled" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether `az aks command invoke` may run commands in the cluster through the Azure API. It is a way in without a network path, controlled by Azure RBAC."
}

variable "key_vault_secrets_provider_enabled" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether to enable the Azure Key Vault provider for the Secrets Store CSI driver, which mounts secrets from a key vault into pods."
}

variable "log_analytics_workspace_id" {
  type        = string
  default     = null
  description = "ID of a Log Analytics workspace that receives the admin audit log (kube-audit-admin) and the Microsoft Entra sign-in log (guard) of the cluster. These are small. The verbose kube-audit category and Container Insights are not used, because their ingestion costs money."
}

variable "diagnostics_enabled" {
  type        = bool
  default     = null
  description = "Whether to create the diagnostic setting. If null, it is created when log_analytics_workspace_id is set. Set it explicitly when the workspace is created in the same configuration, because Terraform cannot count the setting by a value that is unknown until apply."
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the cluster."
}
