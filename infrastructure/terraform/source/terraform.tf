terraform {
  required_version = "~> 1.0"

  backend "azurerm" {
    use_azuread_auth     = true
    resource_group_name  = "rg-proto-source-gerwestce"
    storage_account_name = "stprotosource00000002"
    container_name       = "tfstate"
    key                  = "proto-source.terraform.tfstate"
  }

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 5.0"
    }
    tailscale = {
      source  = "tailscale/tailscale"
      version = "~> 0.29"
    }
    postgresql = {
      source  = "cyrilgdn/postgresql"
      version = "~> 1.27"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}

provider "azurerm" {
  features {}
  subscription_id     = var.subscription_id
  storage_use_azuread = true
}

# Credentials come from the environment (and optionally TAILSCALE_TAILNET):
#   - locally a personal API access token: TAILSCALE_API_KEY
#   - in GitHub Actions a federated identity: TAILSCALE_OAUTH_CLIENT_ID and TAILSCALE_AUDIENCE,
#     the provider then exchanges the OIDC token of the workflow
provider "tailscale" {}

# The roles inside the PostgreSQL server (postgresql-roles.tf). No password: the provider asks for an
# access token of the signed-in Azure identity and uses it as the password of postgresql_username:
#   - in GitHub Actions the terraform identity of this subscription (an Entra administrator of the
#     server), through the Azure CLI session of the workflow (azure_login of the shared workflow)
#   - on a workstation your own `az login`, as a member of the group of the administrators, who sign in
#     with the name of the group: -var 'postgresql_username=PostgreSQL admins PROTO SOURCE'
# The server has no public endpoint: both need the tailnet (the workflow joins it). The provider only
# connects when it has something to read or change, so a plan without roles in the state does not.
provider "postgresql" {
  host                = local.postgresql_host
  port                = 5432
  database            = "postgres"
  username            = var.postgresql_username
  sslmode             = "require"
  connect_timeout     = 30
  azure_identity_auth = true
  azure_tenant_id     = var.tenant_id

  # An Entra administrator is a member of azure_pg_admin, not a superuser.
  superuser = false
}
