# Collects the audit log of the Key Vault. Analytics logs are free for the first
# 5 GB per month and billing account and cost about 3 per GB afterwards. The vault
# writes a few kilobytes per day, and the daily quota caps the ingestion at about
# 3 GB per month, so this cannot become expensive.
resource "azurerm_log_analytics_workspace" "this" {
  name                = "log-${local.suffix}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  sku               = "PerGB2018"
  retention_in_days = 30
  daily_quota_gb    = 0.1

  depends_on = [azurerm_resource_provider_registration.this]
}
