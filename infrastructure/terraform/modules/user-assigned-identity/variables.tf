variable "name" {
  type        = string
  nullable    = false
  description = "Name of the user-assigned identity (3-128 characters, letters, digits, hyphens and underscores)."

  validation {
    condition     = can(regex("^[a-zA-Z0-9][a-zA-Z0-9_-]{2,127}$", var.name))
    error_message = "The name must be 3-128 characters, start with a letter or digit and contain only letters, digits, hyphens and underscores."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the identity is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the identity is created."
}

variable "register_resource_provider" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether to register the Microsoft.ManagedIdentity resource provider in the subscription of the passed azurerm provider. Registration is a property of the subscription, so enable it for at most one instance of this module per subscription and not at all if the provider is registered elsewhere."
}

variable "role_assignments" {
  type = map(object({
    scope                = string
    role_definition_name = string
  }))
  default     = {}
  nullable    = false
  description = "Role assignments of the identity, keyed by an arbitrary static name. The scope is the resource ID the role is granted on, for example \"/subscriptions/<id>\"."
}

variable "federated_identity_credentials" {
  type = map(object({
    subject   = string
    issuer    = optional(string, "https://token.actions.githubusercontent.com")
    audiences = optional(list(string), ["api://AzureADTokenExchange"])
  }))
  default     = {}
  nullable    = false
  description = "Federated identity credentials, keyed by credential name. They let an external identity provider, GitHub Actions by default, exchange its tokens for tokens of this identity without a secret. The subject must match the token exactly, for example \"repo:<owner>/<repo>:ref:refs/heads/main\"."
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the identity."
}
