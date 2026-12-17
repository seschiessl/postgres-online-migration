locals {
  hostname = coalesce(var.hostname, substr(var.name, 0, 63))
}

# Changing this resource re-enrols the subnet router: it replaces the auth key
# (and with it the secret) and the VM. Change enrollment_generation, or run
#   terraform apply -replace='module.<name>.terraform_data.enrollment'
# to do so on purpose, for example after the VM has been deleted from the tailnet.
resource "terraform_data" "enrollment" {
  triggers_replace = var.enrollment_generation
}

# Single-use and short-lived: the key is consumed by the first boot of the VM.
resource "tailscale_tailnet_key" "this" {
  description   = var.name
  reusable      = false
  ephemeral     = false
  preauthorized = true
  expiry        = var.auth_key_expiry
  tags          = var.tailscale_tags

  lifecycle {
    replace_triggered_by = [terraform_data.enrollment]
  }
}

resource "azurerm_key_vault_secret" "auth_key" {
  name         = var.secret_name
  value        = tailscale_tailnet_key.this.key
  key_vault_id = var.key_vault_id
  content_type = "text/plain"
  tags         = var.tags
}

resource "azurerm_public_ip" "this" {
  count = var.public_ip_enabled ? 1 : 0

  name                = "pip-${var.name}"
  resource_group_name = var.resource_group_name
  location            = var.location
  sku                 = "Standard"
  allocation_method   = "Static"
  tags                = var.tags
}

resource "azurerm_network_interface" "this" {
  name                = "nic-${var.name}"
  resource_group_name = var.resource_group_name
  location            = var.location
  tags                = var.tags

  # Required for a subnet router to forward traffic that is not addressed to it.
  ip_forwarding_enabled = true

  ip_configuration {
    name                          = "internal"
    subnet_id                     = var.subnet_id
    private_ip_address_allocation = var.private_ip_address == null ? "Dynamic" : "Static"
    private_ip_address            = var.private_ip_address
    public_ip_address_id          = one(azurerm_public_ip.this[*].id)
  }

  lifecycle {
    precondition {
      condition     = !var.dns_forwarder_enabled || var.private_ip_address != null
      error_message = "dns_forwarder_enabled needs a fixed private_ip_address: dnsmasq listens on it."
    }
  }
}

resource "azurerm_linux_virtual_machine" "this" {
  name                = "vm-${var.name}"
  computer_name       = local.hostname
  resource_group_name = var.resource_group_name
  location            = var.location
  size                = var.vm_size
  tags                = var.tags

  admin_username                  = var.admin_username
  disable_password_authentication = true
  network_interface_ids           = [azurerm_network_interface.this.id]

  secure_boot_enabled = true
  vtpm_enabled        = true

  admin_ssh_key {
    username   = var.admin_username
    public_key = var.admin_ssh_public_key
  }

  identity {
    type = "SystemAssigned"
  }

  os_disk {
    caching              = "ReadWrite"
    storage_account_type = var.os_disk_storage_account_type
  }

  source_image_reference {
    publisher = var.source_image_reference.publisher
    offer     = var.source_image_reference.offer
    sku       = var.source_image_reference.sku
    version   = var.source_image_reference.version
  }

  boot_diagnostics {}

  custom_data = base64encode(templatefile("${path.module}/templates/cloud-init.yaml.tftpl", {
    key_vault_uri = var.key_vault_uri
    secret_name   = azurerm_key_vault_secret.auth_key.name
    hostname      = local.hostname
    routes        = join(",", var.advertised_routes)
    ssh_enabled   = var.tailscale_ssh_enabled
    accept_dns    = var.tailscale_accept_dns
    dns_forwarder = var.dns_forwarder_enabled
    dns_address   = var.private_ip_address

    tailscale_version = var.tailscale_version
    apt_key           = file("${path.module}/templates/tailscale-apt-key.asc")
  }))

  lifecycle {
    replace_triggered_by = [terraform_data.enrollment]
  }
}

# The VM reads the auth key with its managed identity on first boot.
resource "azurerm_role_assignment" "key_vault_secrets_user" {
  scope                = var.key_vault_id
  role_definition_name = "Key Vault Secrets User"
  principal_id         = azurerm_linux_virtual_machine.this.identity[0].principal_id
  principal_type       = "ServicePrincipal"
}
