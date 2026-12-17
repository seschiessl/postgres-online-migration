variable "name" {
  type        = string
  nullable    = false
  description = "Name of the key vault (3-24 characters, letters, digits and hyphens, globally unique)."

  validation {
    condition     = can(regex("^[a-zA-Z][a-zA-Z0-9-]{1,22}[a-zA-Z0-9]$", var.name)) && !can(regex("--", var.name))
    error_message = "The name must be 3-24 characters, start with a letter, end with a letter or digit, contain only letters, digits and hyphens, and not contain consecutive hyphens."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the key vault is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the key vault is created."
}

variable "tenant_id" {
  type        = string
  nullable    = false
  description = "ID of the Microsoft Entra tenant that is used for authenticating requests to the key vault."
}

variable "sku_name" {
  type        = string
  default     = "standard"
  nullable    = false
  description = "SKU of the key vault."

  validation {
    condition     = contains(["standard", "premium"], var.sku_name)
    error_message = "The sku_name must be either \"standard\" or \"premium\"."
  }
}

variable "soft_delete_retention_days" {
  type        = number
  default     = 7
  nullable    = false
  description = "Number of days that deleted items are retained (7-90). Cannot be changed after the key vault is created."

  validation {
    condition     = var.soft_delete_retention_days >= 7 && var.soft_delete_retention_days <= 90
    error_message = "The soft_delete_retention_days must be between 7 and 90."
  }
}

variable "purge_protection_enabled" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether purge protection is enabled. Once enabled, it cannot be disabled again."
}

variable "public_network_access_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether the key vault is reachable over the public network. Set to false together with a private endpoint; Terraform then needs a network path to the vault to manage its data plane."
}

variable "network_acls" {
  type = object({
    default_action             = optional(string, "Allow")
    bypass                     = optional(string, "AzureServices")
    ip_rules                   = optional(set(string), [])
    virtual_network_subnet_ids = optional(set(string), [])
  })
  default     = null
  description = "Network rules of the key vault. If null, no network rules are configured."

  validation {
    condition     = var.network_acls == null ? true : contains(["Allow", "Deny"], var.network_acls.default_action)
    error_message = "The network_acls.default_action must be either \"Allow\" or \"Deny\"."
  }

  validation {
    condition     = var.network_acls == null ? true : contains(["AzureServices", "None"], var.network_acls.bypass)
    error_message = "The network_acls.bypass must be either \"AzureServices\" or \"None\"."
  }
}

variable "role_assignments" {
  type = map(object({
    principal_id         = string
    role_definition_name = string
    principal_type       = optional(string)
  }))
  default     = {}
  nullable    = false
  description = "Role assignments on the key vault, keyed by an arbitrary static name. For example \"Key Vault Secrets Officer\" or \"Key Vault Secrets User\"."
}

variable "private_endpoint" {
  type = object({
    subnet_id            = string
    private_dns_zone_ids = optional(list(string), [])
    name                 = optional(string)
  })
  default     = null
  description = "Private endpoint for the key vault. The subnet and the privatelink.vaultcore.azure.net private DNS zone are not created by this module. If null, no private endpoint is created."
}

variable "log_analytics_workspace_id" {
  type        = string
  default     = null
  description = "ID of a Log Analytics workspace that receives the audit logs and metrics of the key vault. If null, no diagnostic setting is created. If the workspace is created in the same configuration, also set diagnostics_enabled: whether a null value is passed is unknown until the workspace exists."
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
  description = "Tags to assign to the key vault and the resources created for it."
}
