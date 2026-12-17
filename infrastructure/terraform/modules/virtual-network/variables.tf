variable "name" {
  type        = string
  nullable    = false
  description = "Name of the virtual network."
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the virtual network and its network security groups are created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the virtual network and its network security groups are created."
}

variable "address_space" {
  type        = list(string)
  nullable    = false
  description = "Address space of the virtual network in CIDR notation."

  validation {
    condition     = length(var.address_space) > 0 && alltrue([for cidr in var.address_space : can(cidrhost(cidr, 0))])
    error_message = "The address_space must contain at least one valid CIDR block."
  }
}

variable "dns_servers" {
  type        = list(string)
  default     = null
  description = "Custom DNS servers of the virtual network. If null, the Azure-provided DNS is used."
}

variable "network_security_groups" {
  type = map(object({
    security_rules = optional(map(object({
      priority  = number
      direction = string
      access    = string
      protocol  = string

      description                  = optional(string)
      source_port_range            = optional(string)
      source_port_ranges           = optional(set(string))
      destination_port_range       = optional(string)
      destination_port_ranges      = optional(set(string))
      source_address_prefix        = optional(string)
      source_address_prefixes      = optional(set(string))
      destination_address_prefix   = optional(string)
      destination_address_prefixes = optional(set(string))
    })), {})
  }))
  default     = {}
  nullable    = false
  description = "Network security groups, keyed by their name. Each holds its security rules keyed by rule name. Azure's default rules (deny all inbound from the internet, allow traffic inside the virtual network) always apply below priority 65000."

  validation {
    condition = alltrue(flatten([
      for nsg in var.network_security_groups : [
        for rule in values(nsg.security_rules) : rule.priority >= 100 && rule.priority <= 4096
      ]
    ]))
    error_message = "The priority of a security rule must be between 100 and 4096."
  }

  validation {
    condition = alltrue(flatten([
      for nsg in var.network_security_groups : [
        for rule in values(nsg.security_rules) :
        contains(["Inbound", "Outbound"], rule.direction) && contains(["Allow", "Deny"], rule.access) && contains(["Tcp", "Udp", "Icmp", "Esp", "Ah", "*"], rule.protocol)
      ]
    ]))
    error_message = "A security rule needs a direction of \"Inbound\" or \"Outbound\", an access of \"Allow\" or \"Deny\" and a protocol of \"Tcp\", \"Udp\", \"Icmp\", \"Esp\", \"Ah\" or \"*\"."
  }
}

variable "subnets" {
  type = map(object({
    address_prefixes                  = list(string)
    default_outbound_access_enabled   = optional(bool, false)
    private_endpoint_network_policies = optional(string)
    service_endpoints                 = optional(set(string), [])
    network_security_group            = optional(string)
    delegation = optional(object({
      name         = string
      service_name = string
      actions      = optional(set(string), [])
    }))
  }))
  default     = {}
  nullable    = false
  description = "Subnets, keyed by their name. network_security_group is the key of an entry of network_security_groups. Default outbound access is disabled because Azure retires it; give workloads an explicit outbound path such as a public IP or a NAT gateway."

  validation {
    condition     = alltrue([for subnet in values(var.subnets) : length(subnet.address_prefixes) > 0 && alltrue([for cidr in subnet.address_prefixes : can(cidrhost(cidr, 0))])])
    error_message = "Every subnet needs at least one valid CIDR block in address_prefixes."
  }

  validation {
    condition     = alltrue([for subnet in values(var.subnets) : subnet.network_security_group == null ? true : contains(keys(var.network_security_groups), subnet.network_security_group)])
    error_message = "The network_security_group of a subnet must be a key of network_security_groups."
  }
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the virtual network and the network security groups."
}
