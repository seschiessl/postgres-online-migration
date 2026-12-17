output "vm_id" {
  description = "ID of the router VM."
  value       = azurerm_linux_virtual_machine.this.id
}

output "vm_name" {
  description = "Name of the router VM."
  value       = azurerm_linux_virtual_machine.this.name
}

output "principal_id" {
  description = "Principal ID of the managed identity of the VM."
  value       = azurerm_linux_virtual_machine.this.identity[0].principal_id
}

output "private_ip_address" {
  description = "Private IP address of the router."
  value       = azurerm_network_interface.this.private_ip_address
}

output "public_ip_address" {
  description = "Public IP address of the router, or null if public_ip_enabled is false. It carries outbound traffic and direct WireGuard connections."
  value       = one(azurerm_public_ip.this[*].ip_address)
}

output "secret_id" {
  description = "ID of the key vault secret that holds the auth key."
  value       = azurerm_key_vault_secret.auth_key.id
}
