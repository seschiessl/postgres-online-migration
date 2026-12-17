module "key_vault" {
  source = "../modules/key-vault"

  name                = "kv-${replace(var.tech_id, "-", "")}-${substr(replace(var.subscription_id, "-", ""), 0, 8)}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tenant_id           = data.azurerm_client_config.current.tenant_id
  tags                = local.tags

  # A deleted vault and its secrets stay recoverable and cannot be purged for the
  # retention period. Once enabled, purge protection cannot be turned off again.
  purge_protection_enabled   = true
  soft_delete_retention_days = 7

  # Audit log of every access to the vault. The workspace is created in this
  # configuration, so whether to create the setting is stated explicitly.
  diagnostics_enabled        = true
  log_analytics_workspace_id = azurerm_log_analytics_workspace.this.id

  # Owner does not grant access to the data plane of a Key Vault. The principals
  # are explicit, not whoever runs Terraform, so that a run from the command line
  # and one from GitHub Actions agree on the assignments.
  role_assignments = {
    for name, principal_id in var.key_vault_secrets_officers : name => {
      principal_id         = principal_id
      role_definition_name = "Key Vault Secrets Officer"
    }
  }

  depends_on = [azurerm_resource_provider_registration.this]
}
