variable "name" {
  type        = string
  nullable    = false
  description = "Name of the registry. It is part of the login server (<name>.azurecr.io), must be unique across Azure, and consists of 5-50 letters and digits."

  validation {
    condition     = can(regex("^[a-zA-Z0-9]{5,50}$", var.name))
    error_message = "The name must be 5-50 letters and digits."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the registry is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the registry is created."
}

variable "sku" {
  type        = string
  default     = "Basic"
  nullable    = false
  description = "Tier of the registry. \"Basic\" is the cheapest. Network rules, private endpoints and zone redundancy need \"Premium\"."

  validation {
    condition     = contains(["Basic", "Standard", "Premium"], var.sku)
    error_message = "The sku must be \"Basic\", \"Standard\" or \"Premium\"."
  }
}

variable "public_network_access_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether the registry is reachable from the internet. Every request still needs a Microsoft Entra token. Only \"Premium\" registries can turn this off."

  validation {
    condition     = var.public_network_access_enabled || var.sku == "Premium"
    error_message = "Only a Premium registry can disable public network access."
  }
}

variable "register_resource_provider" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether to register the Microsoft.ContainerRegistry resource provider in the subscription of the passed azurerm provider. Registration is a property of the subscription, so enable it for at most one instance of this module per subscription and not at all if the provider is registered elsewhere."
}

variable "role_assignments" {
  type = map(object({
    principal_id         = string
    role_definition_name = string
    principal_type       = optional(string)
  }))
  default     = {}
  nullable    = false
  description = "Role assignments on the registry, keyed by an arbitrary static name, for example \"AcrPush\" for a pipeline. A cluster pulls with the AcrPull role of its kubelet identity, which the kubernetes cluster module assigns."
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the registry."
}
