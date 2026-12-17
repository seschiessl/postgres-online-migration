# Identities of GitHub Actions workflows that work with the images in the registry. They sign
# in with OIDC, there is no secret. The subject of a credential has to match the token of the
# workflow exactly; GitHub's immutable format contains the numeric ID of the owner and of the
# repository, so a renamed or recycled name cannot inherit the access.
#
#   push (AcrPush)  the build of an application: pushes the image from the branch main.
#   read (AcrPull)  the workflow that proposes new image digests to the GitOps repository: it
#                   reads which digest the tag main points to, from the branch main.
locals {
  github_subject = { for repository, id in merge(var.ci_image_pushers, var.ci_image_readers) :
    repository => "repo:${var.github_owner}@${var.github_owner_id}/${repository}@${id}:ref:refs/heads/main"
  }
}

module "ci_image_pusher" {
  source   = "../modules/user-assigned-identity"
  for_each = var.ci_image_pushers

  name                = "id-ci-push-${each.key}-${var.location_short}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  role_assignments = {
    push = {
      scope                = module.container_registry.id
      role_definition_name = "AcrPush"
    }
  }

  federated_identity_credentials = {
    "github-${each.key}-main" = {
      subject = local.github_subject[each.key]
    }
  }
}

module "ci_image_reader" {
  source   = "../modules/user-assigned-identity"
  for_each = var.ci_image_readers

  name                = "id-ci-read-${each.key}-${var.location_short}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  role_assignments = {
    pull = {
      scope                = module.container_registry.id
      role_definition_name = "AcrPull"
    }
  }

  federated_identity_credentials = {
    "github-${each.key}-main" = {
      subject = local.github_subject[each.key]
    }
  }
}
