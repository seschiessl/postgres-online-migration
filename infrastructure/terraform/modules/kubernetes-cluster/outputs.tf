output "id" {
  description = "Resource ID of the cluster."
  value       = azurerm_kubernetes_cluster.this.id
}

output "name" {
  description = "Name of the cluster."
  value       = azurerm_kubernetes_cluster.this.name
}

output "fqdn" {
  description = "Public DNS name of the API server. For a private cluster it resolves to the private IP address (if private_cluster_public_fqdn_enabled)."
  value       = azurerm_kubernetes_cluster.this.fqdn
}

output "private_fqdn" {
  description = "Private DNS name of the API server of a private cluster, null for a public cluster."
  value       = azurerm_kubernetes_cluster.this.private_fqdn
}

output "host" {
  description = "URL of the API server, for the host argument of the kubernetes and helm providers. With local accounts disabled, sign in with the Microsoft Entra ID of the caller (kubelogin or the azure CLI), not with a client certificate."
  value       = try(azurerm_kubernetes_cluster.this.kube_config[0].host, null)
}

output "cluster_ca_certificate" {
  description = "Base64 encoded certificate authority of the API server."
  value       = try(azurerm_kubernetes_cluster.this.kube_config[0].cluster_ca_certificate, null)
  sensitive   = true
}

output "oidc_issuer_url" {
  description = "Issuer URL of the cluster for federated credentials of workload identities."
  value       = azurerm_kubernetes_cluster.this.oidc_issuer_url
}

output "kubelet_identity_object_id" {
  description = "Object ID of the kubelet identity, which pulls images."
  value       = local.kubelet_object_id
}

output "node_resource_group" {
  description = "Name of the resource group that holds the nodes, the load balancer and the disks."
  value       = azurerm_kubernetes_cluster.this.node_resource_group
}
