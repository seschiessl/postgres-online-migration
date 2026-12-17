variable "name" {
  type        = string
  nullable    = false
  description = "Name of the server. It is part of the host name and must be unique across Azure: 3-63 lowercase letters, digits and hyphens, starting and ending with a letter or digit."

  validation {
    condition     = can(regex("^[a-z0-9]([a-z0-9-]{1,61})[a-z0-9]$", var.name))
    error_message = "The name must be 3-63 lowercase letters, digits and hyphens, starting and ending with a letter or digit."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the server is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the server is created."
}

variable "tenant_id" {
  type        = string
  nullable    = false
  description = "ID of the Microsoft Entra tenant that signs the users in."
}

variable "delegated_subnet_id" {
  type        = string
  nullable    = false
  description = "ID of the subnet of the server. It has to be delegated to Microsoft.DBforPostgreSQL/flexibleServers and holds nothing but the server. The server gets no public endpoint."
}

variable "private_dns_zone_id" {
  type        = string
  nullable    = false
  description = "ID of the private DNS zone in which the server registers its name. Its name has to end with .postgres.database.azure.com, and the zone has to be linked to the virtual network of the subnet before the server is created."

  validation {
    condition     = can(regex("(?i)/privateDnsZones/[^/]+\\.postgres\\.database\\.azure\\.com$", var.private_dns_zone_id))
    error_message = "The private DNS zone must be named <name>.postgres.database.azure.com."
  }
}

variable "postgresql_version" {
  type        = string
  default     = "18"
  nullable    = false
  description = "Major version of PostgreSQL. Upgrading in place is possible later and causes downtime, downgrading recreates the server."

  validation {
    condition     = contains(["14", "15", "16", "17", "18"], var.postgresql_version)
    error_message = "The postgresql_version must be 14, 15, 16, 17 or 18 (versions 11 to 13 are in paid extended support)."
  }
}

variable "sku_name" {
  type        = string
  default     = "B_Standard_B1ms"
  nullable    = false
  description = "Compute size: tier and size, for example \"B_Standard_B1ms\" (burstable, 1 vCore, 2 GiB, the cheapest), \"GP_Standard_D2s_v3\" or \"MO_Standard_E2s_v3\"."

  validation {
    condition     = can(regex("^(B|GP|MO)_Standard_[A-Za-z0-9_]+$", var.sku_name))
    error_message = "The sku_name must look like B_Standard_B1ms, GP_Standard_D2s_v3 or MO_Standard_E2s_v3."
  }
}

variable "storage_mb" {
  type        = number
  default     = 32768
  nullable    = false
  description = "Size of the storage in MiB, 32768 (32 GiB) is the smallest. It can only be increased."

  validation {
    condition     = var.storage_mb >= 32768
    error_message = "The storage_mb must be at least 32768."
  }
}

variable "storage_tier" {
  type        = string
  default     = null
  description = "Performance tier of the storage (P4, P6, ...). null takes the default of the size, P4 for 32 GiB."
}

variable "auto_grow_enabled" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether the storage grows by itself when it is almost full. Off by default, so that the cost cannot grow unnoticed. Storage cannot be made smaller again."
}

variable "backup_retention_days" {
  type        = number
  default     = 7
  nullable    = false
  description = "Days of point-in-time restore. Automated backups cannot be switched off, 7 is the minimum. Their storage is included in the price up to the size of the provisioned storage."

  validation {
    condition     = var.backup_retention_days >= 7 && var.backup_retention_days <= 35
    error_message = "The backup_retention_days must be between 7 and 35."
  }
}

variable "zone" {
  type        = string
  default     = null
  description = "Availability zone of the server, used when the server is created. null lets Azure choose (the choice is kept, later changes of this input are ignored: a single node does not move)."
}

variable "maintenance_window" {
  type = object({
    day_of_week  = optional(number, 0)
    start_hour   = optional(number, 0)
    start_minute = optional(number, 0)
  })
  default     = null
  description = "Window of the monthly maintenance, in UTC (day_of_week 0 is Sunday). null lets Azure choose."
}

variable "administrators" {
  type = map(object({
    object_id      = string
    principal_name = string
    principal_type = string
  }))
  default     = {}
  nullable    = false
  description = "Microsoft Entra administrators of the server, keyed by an arbitrary static name. principal_name is the name that signs in: the user principal name of a user, the name of a group or of a service principal. principal_type is User, Group or ServicePrincipal. The roles of applications are created in the database afterwards (pgaadauth_create_principal), that is not something an ARM resource can do."

  validation {
    condition     = alltrue([for a in values(var.administrators) : contains(["User", "Group", "ServicePrincipal"], a.principal_type)])
    error_message = "The principal_type must be User, Group or ServicePrincipal."
  }
}

variable "databases" {
  type = map(object({
    charset   = optional(string, "UTF8")
    collation = optional(string, "en_US.utf8")
  }))
  default     = {}
  nullable    = false
  description = "Databases to create, keyed by name."
}

variable "configurations" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Server parameters, for example { \"azure.extensions\" = \"pg_trgm,uuid-ossp\" } to allow extensions."
}

variable "register_resource_provider" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether to register the Microsoft.DBforPostgreSQL resource provider in the subscription of the passed azurerm provider. Registration is a property of the subscription, so enable it for at most one instance of this module per subscription and not at all if the provider is registered elsewhere."
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the server."
}
