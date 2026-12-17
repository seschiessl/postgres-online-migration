variable "name" {
  type        = string
  nullable    = false
  description = "Name of the router. The resources are named vm-<name>, nic-<name> and pip-<name>, and the default hostname is <name>."

  validation {
    condition     = can(regex("^[a-zA-Z0-9][a-zA-Z0-9-]{0,61}[a-zA-Z0-9]$", var.name))
    error_message = "The name must be 2-63 characters, start and end with a letter or digit and contain only letters, digits and hyphens."
  }
}

variable "resource_group_name" {
  type        = string
  nullable    = false
  description = "Name of the resource group in which the router is created."
}

variable "location" {
  type        = string
  nullable    = false
  description = "Azure region in which the router is created."
}

variable "subnet_id" {
  type        = string
  nullable    = false
  description = "ID of the subnet the router is placed in. The subnet and its network security group are not created by this module."
}

variable "key_vault_id" {
  type        = string
  nullable    = false
  description = "ID of the key vault that stores the auth key. The deployer needs permission to write secrets, for example Key Vault Secrets Officer. This module grants the VM the Key Vault Secrets User role on the vault."
}

variable "key_vault_uri" {
  type        = string
  nullable    = false
  description = "URI of the key vault, for example https://kv-example.vault.azure.net/."
}

variable "advertised_routes" {
  type        = list(string)
  nullable    = false
  description = "CIDR blocks the router advertises to the tailnet. They must be approved in the tailnet policy, for example with autoApprovers, and must not overlap with any other network reachable through the tailnet."

  validation {
    condition     = length(var.advertised_routes) > 0 && alltrue([for cidr in var.advertised_routes : can(cidrhost(cidr, 0))])
    error_message = "The advertised_routes must contain at least one valid CIDR block."
  }
}

variable "tailscale_tags" {
  type        = set(string)
  nullable    = false
  description = "Tailscale tags applied to the router, for example [\"tag:az-proto-source\"]. They must be defined in the tagOwners of the tailnet policy and the OAuth client of the tailscale provider must be allowed to use them."

  validation {
    condition     = length(var.tailscale_tags) > 0 && alltrue([for tag in var.tailscale_tags : startswith(tag, "tag:")])
    error_message = "The tailscale_tags must contain at least one tag, and every tag must start with \"tag:\"."
  }
}

variable "admin_ssh_public_key" {
  type        = string
  nullable    = false
  description = "SSH public key of the administrator account. SSH is not exposed, access goes through Tailscale SSH."
}

variable "admin_username" {
  type        = string
  default     = "azureuser"
  nullable    = false
  description = "Name of the administrator account of the VM."
}

variable "hostname" {
  type        = string
  default     = null
  description = "Hostname of the VM and name of the machine in the tailnet. Defaults to the name of the router."
}

variable "vm_size" {
  type        = string
  default     = "Standard_B2ts_v2"
  nullable    = false
  description = "Size of the VM."
}

variable "os_disk_storage_account_type" {
  type        = string
  default     = "StandardSSD_LRS"
  nullable    = false
  description = "Storage type of the OS disk."
}

variable "source_image_reference" {
  type = object({
    publisher = string
    offer     = string
    sku       = string
    version   = optional(string, "latest")
  })
  default = {
    publisher = "Canonical"
    offer     = "ubuntu-24_04-lts"
    sku       = "server"
    version   = "latest"
  }
  nullable    = false
  description = "Image of the VM. It must be Ubuntu, because the cloud-init script installs Tailscale from its apt repository for Ubuntu."
}

variable "public_ip_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether the router gets a static public IP. Without one, it needs another outbound path, such as a NAT gateway, to reach the Tailscale coordination server, and peers can only connect to it through relays."
}

variable "secret_name" {
  type        = string
  default     = "tailscale-auth-key"
  nullable    = false
  description = "Name of the key vault secret that holds the auth key."
}

variable "auth_key_expiry" {
  type        = number
  default     = 86400
  nullable    = false
  description = "Seconds until the single-use auth key expires. The VM consumes it on its first boot."
}

variable "tailscale_version" {
  type        = string
  default     = "1.104.7"
  nullable    = false
  description = "Exact version of the Tailscale package, as listed in https://pkgs.tailscale.com/stable/ubuntu/dists/noble/main/binary-amd64/Packages. The package is held at this version. Changing it replaces the VM, because the script only runs on first boot."

  validation {
    condition     = can(regex("^[0-9]+\\.[0-9]+\\.[0-9]+$", var.tailscale_version))
    error_message = "The version must look like 1.104.7."
  }
}

variable "enrollment_generation" {
  type        = string
  default     = "1"
  nullable    = false
  description = "Change this value to re-enrol the router on purpose, for example after you deleted the machine from the tailnet. It replaces the auth key, the secret and the VM together."
}

variable "tailscale_ssh_enabled" {
  type        = bool
  default     = true
  nullable    = false
  description = "Whether Tailscale SSH is enabled on the router. The tailnet policy must allow it in its ssh section."
}

variable "tailscale_accept_dns" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether the router accepts the DNS configuration of the tailnet."
}

variable "tags" {
  type        = map(string)
  default     = {}
  nullable    = false
  description = "Tags to assign to the Azure resources created for the router."
}

variable "private_ip_address" {
  type        = string
  default     = null
  description = "Fixed private IP address of the router in its subnet. Dynamic if null. Needed for dns_forwarder_enabled, and handy for a name server entry of the tailnet that points at the router."

  validation {
    condition     = var.private_ip_address == null || can(regex("^([0-9]{1,3}\\.){3}[0-9]{1,3}$", var.private_ip_address))
    error_message = "The private_ip_address must be an IPv4 address."
  }
}

variable "dns_forwarder_enabled" {
  type        = bool
  default     = false
  nullable    = false
  description = "Whether the router answers DNS queries on its private IP address (dnsmasq) and forwards them to Azure's resolver (168.63.129.16). Every virtual network has its own view of the private DNS zones, so with two routers in two networks the tailnet cannot ask Azure's resolver through both: a name server entry that points at this address (reached through the route of the virtual network) asks the router of the right network. Needs private_ip_address."
}
