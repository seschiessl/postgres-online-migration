output "router_vm_name" {
  value       = module.router.vm_name
  description = "Name of the Tailscale subnet router VM."
}

output "router_public_ip" {
  value       = module.router.public_ip_address
  description = "Public IP of the subnet router, only used for outbound traffic and direct WireGuard connections."
}

output "key_vault_name" {
  value       = module.key_vault.name
  description = "Name of the Key Vault."
}

output "vnet_id" {
  value       = module.virtual_network.id
  description = "ID of the virtual network."
}

output "postgresql_server_name" {
  value       = module.postgresql.name
  description = "Name of the PostgreSQL flexible server (for the power workflow and az postgres)."
}

output "postgresql_fqdn" {
  value       = module.postgresql.fqdn
  description = "Host name of the PostgreSQL server. It resolves to a private address in snet-postgresql, through the split DNS of the tailnet and the private zone of the virtual network."
}

output "aks_cluster_name" {
  value       = module.aks.name
  description = "Name of the AKS cluster. Sign in with `az aks get-credentials` and kubelogin, through the tailnet."
}

output "aks_fqdn" {
  value       = module.aks.private_fqdn
  description = "Private DNS name of the API server of the AKS cluster. It resolves to a private address in snet-aks, through the split DNS of the tailnet."
}

output "dns_domain" {
  value       = var.dns_domain
  description = "Domain of the applications in the cluster."
}

output "dns_zone_name_servers" {
  value       = azurerm_dns_zone.acme.name_servers
  description = "Name servers of the public zone. Set them as NS records for the domain at its registrar or DNS host, so that cert-manager can solve the DNS-01 challenge."
}

output "gateway_ip" {
  value       = local.gateway_ip
  description = "Fixed address of the internal load balancer of Envoy Gateway. The wildcard record of the private zone points to it, and so must the EnvoyProxy in argocd-proto."
}

output "cert_manager_identity_client_id" {
  value       = module.cert_manager_identity.client_id
  description = "Client ID of the identity that cert-manager uses for the DNS-01 challenge. It is not a secret, it goes into the issuer in argocd-proto."
}
