output "id" {
  description = "Resource ID of the server."
  value       = azurerm_postgresql_flexible_server.this.id
}

output "name" {
  description = "Name of the server."
  value       = azurerm_postgresql_flexible_server.this.name
}

output "fqdn" {
  description = "Host name of the server. It resolves to a private address in the delegated subnet, through the private DNS zone."
  value       = azurerm_postgresql_flexible_server.this.fqdn
}

output "database_names" {
  description = "Names of the databases that the module created."
  value       = [for database in azurerm_postgresql_flexible_server_database.this : database.name]
}
