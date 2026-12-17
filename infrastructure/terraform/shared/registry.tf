# The container registry that the clusters of the other subscriptions pull their
# images from. A registry name is global and a registry cannot be moved, which is
# why it lives in its own subscription.
module "container_registry" {
  source = "../modules/container-registry"

  name                = "cr${replace(var.tech_id, "-", "")}${substr(replace(var.subscription_id, "-", ""), 0, 8)}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  register_resource_provider = true
}

# A cluster pulls with the AcrPull role of its kubelet identity, which the kubernetes
# cluster module assigns from the pipeline of the cluster. Those pipelines run in other
# subscriptions and are not owners here, so they get a narrow right instead: they can
# assign AcrPull on this registry, and nothing else.
resource "azurerm_role_assignment" "acr_pull_assigner" {
  for_each = var.acr_pull_assigners

  scope                = module.container_registry.id
  role_definition_name = "Role Based Access Control Administrator"
  principal_id         = each.value
  principal_type       = "ServicePrincipal"

  condition_version = "2.0"
  condition         = local.acr_pull_only_condition
}
