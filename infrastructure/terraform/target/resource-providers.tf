# Subscriptions only have a few resource providers registered by default and
# azurerm >= 5.0 does not register any on its own. Microsoft.Storage, Microsoft.ManagedIdentity and
# Microsoft.Compute are registered by the management repository (move Microsoft.Compute here when convenient).
resource "azurerm_resource_provider_registration" "this" {
  for_each = toset([
    "Microsoft.ContainerService",
    "Microsoft.DBforPostgreSQL",
    "Microsoft.KeyVault",
    "Microsoft.Insights",
    "Microsoft.Kubernetes",
    "Microsoft.KubernetesConfiguration",
    "Microsoft.Network",
    "Microsoft.OperationalInsights",
  ])

  name = each.value
}
