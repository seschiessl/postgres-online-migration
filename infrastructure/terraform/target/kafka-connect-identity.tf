# The identity of Kafka Connect of the migration experiments (argocd-proto, clusters/proto-target/kafka-connect). The
# pod signs in to this server with a Microsoft Entra token (workload identity), so the Debezium JDBC sink needs no
# password for the target; the role of the same name in the database is in postgresql-roles.tf. The password of the
# source (replication connection) is a different thing and comes from the Key Vault of PROTO SOURCE.
module "kafka_connect_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-connect-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  federated_identity_credentials = {
    kafka-connect = {
      issuer  = module.aks.oidc_issuer_url
      subject = "system:serviceaccount:kafka-connect:kafka-connect"
    }
  }
}

output "kafka_connect_identity_client_id" {
  value       = module.kafka_connect_identity.client_id
  description = "Client ID of the identity of Kafka Connect: the annotation azure.workload.identity/client-id of its service account in argocd-proto (clusters/proto-target/kafka-connect/serviceaccount.yaml). Not a secret."
}

# What Kafka Connect reads from the Key Vault of this subscription: the Kafka API key of Confluent Cloud (tf-confluent
# writes it there) and the bootstrap servers. Read only, no other secret of the vault is needed. The password of the
# replication role is in the Key Vault of PROTO SOURCE: the role assignment there is in tf-az-proto-source
# (key_vault_secrets_readers), because only that repository may change that vault.
resource "azurerm_role_assignment" "kafka_connect_secrets" {
  scope                = module.key_vault.id
  role_definition_name = "Key Vault Secrets User"
  principal_id         = module.kafka_connect_identity.principal_id
}

output "kafka_connect_identity_principal_id" {
  value       = module.kafka_connect_identity.principal_id
  description = "Principal ID of the identity of Kafka Connect: the value of key_vault_secrets_readers in tf-az-proto-source, which gives it read access to the password of the replication role there. Not a secret."
}
