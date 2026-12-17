output "id" {
  description = "ID of the key vault."
  value       = azurerm_key_vault.this.id
}

output "name" {
  description = "Name of the key vault."
  value       = azurerm_key_vault.this.name
}

output "vault_uri" {
  description = "URI of the key vault, used to access its data plane."
  value       = azurerm_key_vault.this.vault_uri
}

output "private_endpoint_id" {
  description = "ID of the private endpoint, or null if none was created."
  value       = one(azurerm_private_endpoint.this[*].id)
}
