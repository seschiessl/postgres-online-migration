# The identity of the own consumer of iteration 3 (service-migration-consumer, argocd-proto clusters/proto-target/migration-consumer).
# The pod signs in to this server with a Microsoft Entra token (workload identity), like the services: no password for the target.
# The role of the same name in the database is in postgresql-roles.tf.
module "migration_consumer_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-consumer-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  federated_identity_credentials = {
    migration-consumer = {
      issuer  = module.aks.oidc_issuer_url
      subject = "system:serviceaccount:migration-consumer:migration-consumer"
    }
  }
}

output "migration_consumer_identity_client_id" {
  value       = module.migration_consumer_identity.client_id
  description = "Client ID of the identity of the consumer: the annotation azure.workload.identity/client-id of its service account and the client ID of its SecretProviderClass in argocd-proto (clusters/proto-target/migration-consumer). Not a secret."
}

# What the consumer reads from the Key Vault of this subscription: the Kafka API key of its service account in Confluent Cloud
# (confluent-consumer-api-key and -secret, written by tf-confluent) and the bootstrap servers. Read only.
resource "azurerm_role_assignment" "migration_consumer_secrets" {
  scope                = module.key_vault.id
  role_definition_name = "Key Vault Secrets User"
  principal_id         = module.migration_consumer_identity.principal_id
}
