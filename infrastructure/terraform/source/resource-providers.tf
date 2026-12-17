# Subscriptions only have a few resource providers registered by default and
# azurerm >= 5.0 does not register any on its own. Microsoft.Storage and
# Microsoft.ManagedIdentity are registered by the management repository.
resource "azurerm_resource_provider_registration" "this" {
  for_each = toset([
    "Microsoft.Compute",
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
