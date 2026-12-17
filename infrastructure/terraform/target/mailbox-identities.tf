# The identities of the two services of the mailbox application (argocd-proto, mailbox/ and
# administration/): a pod signs in to the PostgreSQL server with a token of its identity, there is no
# password anywhere. The identities have no role in Azure; the roles inside the database are in
# postgresql-roles.tf. The federated credential lets the service account of the same name exchange its
# token for a token of the identity.
module "mailbox_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-mailbox-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  federated_identity_credentials = {
    service-mailbox = {
      issuer  = module.aks.oidc_issuer_url
      subject = "system:serviceaccount:service-mailbox:service-mailbox"
    }
  }
}

module "administration_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-administration-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  federated_identity_credentials = {
    service-administration = {
      issuer  = module.aks.oidc_issuer_url
      subject = "system:serviceaccount:service-administration:service-administration"
    }
  }
}
