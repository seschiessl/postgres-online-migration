variable "subscription_id" {
  type        = string
  description = "ID of the subscription."
}

variable "location" {
  type        = string
  description = "Azure region where the resources exist."
}

variable "location_short" {
  type        = string
  description = "Short name of the Azure region where the resources exist."
}

variable "tech_id" {
  type        = string
  description = "Technical identifier of the subscription."
}

variable "vnet_address_space" {
  type        = list(string)
  description = "Address space of the virtual network. Must not overlap with any other network that is reachable through the tailnet."
}

variable "router_subnet_address_prefix" {
  type        = string
  description = "Address prefix of the subnet the Tailscale subnet router is placed in."
}

variable "aks_subnet_address_prefix" {
  type        = string
  description = "Address prefix of the subnet of the AKS nodes and of the private endpoint of the API server. It has to be inside vnet_address_space, so that the Tailscale router advertises it."
}

variable "postgresql_subnet_address_prefix" {
  type        = string
  description = "Address prefix of the subnet of the PostgreSQL flexible server. It is delegated to the service and holds nothing else, a /28 is the smallest it accepts. It has to be inside vnet_address_space, so that the Tailscale router advertises it."
}

variable "postgresql_administrators" {
  type = map(object({
    object_id      = string
    principal_name = string
    principal_type = string
  }))
  description = "Microsoft Entra administrators of the PostgreSQL server, keyed by an arbitrary static name: the object ID, the name that signs in and User, Group or ServicePrincipal. A group, managed in tf-entra-id (output postgresql_admins_proto_target)."
}

variable "tenant_id" {
  type        = string
  description = "ID of the Microsoft Entra tenant that signs in to the PostgreSQL server (the same as of the subscription)."
}

variable "postgresql_username" {
  type        = string
  description = "Name of the Entra administrator that the postgresql provider signs in as: the terraform identity of this subscription in the pipeline. On a workstation it is the name of the group of the administrators (PostgreSQL admins PROTO TARGET), with your own az login, see terraform.tf."
}

variable "aks_vm_size" {
  type        = string
  description = "Size of the node of the AKS cluster. Check that the subscription may deploy it in the region (az vm list-skus ... --all true), and that it has quota for the node and one surge node."
  default     = "Standard_B2ls_v2"
}

variable "aks_min_node_count" {
  type        = number
  description = "Minimum number of nodes of the AKS cluster. The cluster autoscaler never goes below it."
  default     = 1
}

variable "aks_max_node_count" {
  type        = number
  description = "Maximum number of nodes of the AKS cluster. Keep room in the quota for one more node while an upgrade runs: the Bsv2 quota has to cover the router, the maximum number of nodes and a surge node."
  default     = 2
}

variable "aks_kubernetes_version" {
  type        = string
  description = "Minor version of Kubernetes of the AKS cluster. AKS installs the patch versions itself."
  default     = "1.36"
}

variable "aks_pod_cidr" {
  type        = string
  description = "Address range of the pods of the AKS cluster. It is not part of the virtual network and must not overlap with any network reachable through the tailnet."
  default     = "10.244.0.0/16"
}

variable "aks_service_cidr" {
  type        = string
  description = "Address range of the Kubernetes services. It must not overlap with the virtual network, the pods or any network reachable through the tailnet."
  default     = "10.245.0.0/16"
}

variable "aks_dns_service_ip" {
  type        = string
  description = "IP address of the cluster DNS service, inside aks_service_cidr."
  default     = "10.245.0.10"
}

variable "aks_container_registry_ids" {
  type        = map(string)
  description = "Resource IDs of container registries, keyed by an arbitrary static name. The kubelet identity of the AKS cluster gets the role AcrPull on each, so that the nodes pull images without a secret. The registry of the shared subscription lets the terraform identity of this subscription assign AcrPull and no other role."
  default     = {}
}

variable "aks_cluster_admins" {
  type = map(object({
    principal_id   = string
    principal_type = string
  }))
  description = "Principals that get the role Azure Kubernetes Service RBAC Cluster Admin on the AKS cluster, keyed by an arbitrary static name. principal_type is \"User\" or \"ServicePrincipal\". The terraform identity of this subscription needs it when Terraform manages resources inside the cluster."
  default     = {}
}

variable "dns_domain" {
  type        = string
  nullable    = false
  description = "Domain under which the applications in the cluster are reachable, for example \"proto-target.example.com\". A private zone in the virtual network holds the records, a public zone only the challenge records for certificates."

  validation {
    condition     = can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.dns_domain))
    error_message = "The dns_domain must be a lowercase domain name with at least two labels."
  }
}

variable "argocd_sso" {
  type = object({
    client_id      = string
    tenant_id      = string
    admin_group_id = string
  })
  default     = null
  description = "Single sign-on of Argo CD with Microsoft Entra ID: the client ID of the app registration, the tenant, and the object ID of the group whose members are Argo CD admins. All three are managed by the repository tf-entra-id (its output argocd_sso) and are identifiers, not secrets. null leaves the single sign-on off."
}

variable "router_vm_size" {
  type        = string
  description = "Size of the Tailscale subnet router VM."
  default     = "Standard_B2ts_v2"
}

variable "admin_username" {
  type        = string
  description = "Name of the administrator account of the subnet router VM."
  default     = "azureuser"
}

variable "admin_ssh_public_key" {
  type        = string
  description = "SSH public key of the administrator account. SSH is not exposed, access goes through Tailscale SSH."
}

variable "tailscale_tag" {
  type        = string
  description = "Tailscale tag applied to the subnet router. It must be defined in the tagOwners of the tailnet policy."
  default     = "tag:az-proto-target"
}

variable "key_vault_secrets_officers" {
  type        = map(string)
  description = "Object IDs of the principals that get Key Vault Secrets Officer on the Key Vault, keyed by an arbitrary static name. They need it to write the Tailscale auth key and to read it back when planning."
}

variable "tags" {
  type        = map(string)
  description = "Additional tags for the resources."
  default     = {}
}

variable "peer" {
  type = object({
    subscription_id      = string
    resource_group_name  = string
    virtual_network_name = string
  })
  description = "The virtual network that this one is peered with: PROTO SOURCE (peering.tf). The terraform identity of this subscription needs Network Contributor on it (tf-az-proto-source, peering_principals)."
}

variable "peer_administration_identity" {
  type = object({
    name         = string
    principal_id = string
  })
  description = "The managed identity of the administration service of the other environment (name and principal ID, identifiers and no secrets). It becomes a role in this server (postgresql-roles.tf), so that one administration service can work with the databases of both environments."
}

variable "postgresql_migration_group" {
  type = object({
    object_id = string
    name      = string
  })
  description = "The Entra group that signs in for the migration experiments (postgresql-roles.tf): its object ID and its name, which is also the name of its role. Managed by tf-entra-id (output postgresql_migration_proto_target)."
}

variable "postgresql_sku_name" {
  type        = string
  default     = "B_Standard_B1ms"
  description = "Compute size of the PostgreSQL server (tier_Standard_size). The burstable B1ms is the cheapest and enough for everyday; it throttles to a baseline when its CPU credits are used up, which the 10 GB experiments do. For the measured runs of the migration experiments config/this.tfvars sets a General Purpose size, which does not throttle. Changing it restarts the server."
}
