# tf-module-az-container-registry

Terraform module that creates a private Azure Container Registry (ACR) in the cheapest tier, plus optional role assignments. Access is Microsoft Entra ID only: the shared admin user and anonymous pull are disabled.

## Usage

```hcl
module "container_registry" {
  source = "git::https://github.com/seschiessl/tf-module-az-container-registry.git?ref=v0.1.0"

  name                = "crexamplegerwestce"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"

  role_assignments = {
    pipeline = {
      principal_id         = azurerm_user_assigned_identity.pipeline.principal_id
      role_definition_name = "AcrPush"
      principal_type       = "ServicePrincipal"
    }
  }
}
```

A cluster pulls images with the `AcrPull` role of its kubelet identity. The [kubernetes cluster module](/infrastructure/terraform/modules/kubernetes-cluster) assigns it when it gets the ID of the registry in `container_registry_ids`.

See [`examples/basic`](examples/basic) for a complete example.

## Secure by default

- The admin user is disabled, so there is no shared password. Pushing and pulling need a Microsoft Entra token and a role (`AcrPush`, `AcrPull`).
- Anonymous pull is disabled.

## What the Basic tier cannot do

The registry is reachable from the internet, because only the Premium tier (about ten times the price) supports private endpoints and network rules. Every request still needs a token, so the exposure is that the login endpoint exists, not that images can be read. `public_network_access_enabled = false` is therefore only accepted for `sku = "Premium"`.

<!-- BEGIN_TF_DOCS -->
## Requirements

| Name | Version |
|------|---------|
| terraform | ~> 1.0 |
| azurerm | ~> 5.0 |

## Providers

| Name | Version |
|------|---------|
| azurerm | ~> 5.0 |

## Resources

| Name | Type |
|------|------|
| [azurerm_container_registry.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/container_registry) | resource |
| [azurerm_resource_provider_registration.container_registry](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/resource_provider_registration) | resource |
| [azurerm_role_assignment.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/role_assignment) | resource |

## Inputs

| Name | Description | Type | Default | Required |
|------|-------------|------|---------|:--------:|
| location | Azure region in which the registry is created. | `string` | n/a | yes |
| name | Name of the registry. It is part of the login server (<name>.azurecr.io), must be unique across Azure, and consists of 5-50 letters and digits. | `string` | n/a | yes |
| public\_network\_access\_enabled | Whether the registry is reachable from the internet. Every request still needs a Microsoft Entra token. Only "Premium" registries can turn this off. | `bool` | `true` | no |
| register\_resource\_provider | Whether to register the Microsoft.ContainerRegistry resource provider in the subscription of the passed azurerm provider. Registration is a property of the subscription, so enable it for at most one instance of this module per subscription and not at all if the provider is registered elsewhere. | `bool` | `false` | no |
| resource\_group\_name | Name of the resource group in which the registry is created. | `string` | n/a | yes |
| role\_assignments | Role assignments on the registry, keyed by an arbitrary static name, for example "AcrPush" for a pipeline. A cluster pulls with the AcrPull role of its kubelet identity, which the kubernetes cluster module assigns. | <pre>map(object({<br/>    principal_id         = string<br/>    role_definition_name = string<br/>    principal_type       = optional(string)<br/>  }))</pre> | `{}` | no |
| sku | Tier of the registry. "Basic" is the cheapest. Network rules, private endpoints and zone redundancy need "Premium". | `string` | `"Basic"` | no |
| tags | Tags to assign to the registry. | `map(string)` | `{}` | no |

## Outputs

| Name | Description |
|------|-------------|
| id | Resource ID of the registry. |
| login\_server | Login server of the registry, the host of the image names (<login server>/<repository>:<tag>). |
| name | Name of the registry. |
<!-- END_TF_DOCS -->

## Contributing and releases

Commits and PR titles follow [Conventional Commits](https://www.conventionalcommits.org/).
Every push to `main` runs [semrel](https://github.com/SemRels/semrel) (configured in `.semrel.yaml`, plugins pinned in `.semrel.lock`), which derives the next
[semantic version](https://semver.org/) from the commits, updates `CHANGELOG.md`, and creates the `vX.Y.Z` tag and GitHub release.

| Commit type                                  | Release |
| -------------------------------------------- | ------- |
| `fix:`                                       | patch   |
| `feat:`                                      | minor   |
| `feat!:` / `BREAKING CHANGE:` footer         | major   |
| `docs:`, `chore:`, `refactor:`, `ci:`, ...   | none    |

The requirements, providers, resources, inputs and outputs above are generated by [terraform-docs](https://terraform-docs.io/) (configured in `.terraform-docs.yml`) when a release is made, so a pull request does not have to touch them.

Run `terraform fmt -recursive`, `terraform validate` and `terraform test` before opening a PR. The checks of a pull request additionally run [tflint](https://github.com/terraform-linters/tflint) and a [Trivy](https://trivy.dev/) scan of the configuration; findings that are accepted on purpose go to `.trivyignore.yaml` with a statement. The workflows are shared and live in [gh-workflows](https://github.com/seschiessl/gh-workflows).
