# tf-module-az-user-assigned-identity

Terraform module that creates an Azure user-assigned managed identity, plus optional role assignments and federated identity credentials, for example to let GitHub Actions sign in without a secret.

## Usage

```hcl
module "identity" {
  source = "git::https://github.com/seschiessl/tf-module-az-user-assigned-identity.git?ref=v0.1.0"

  name                = "id-terraform-example-gerwestce-001"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"

  role_assignments = {
    owner = {
      scope                = "/subscriptions/00000000-0000-0000-0000-000000000000"
      role_definition_name = "Owner"
    }
  }

  federated_identity_credentials = {
    example-main = {
      subject = "repo:owner/repo:ref:refs/heads/main"
    }
  }
}
```

See [`examples/basic`](examples/basic) for a complete example.

## Role assignments

`role_assignments` is keyed by an arbitrary static name, so adding or removing one entry does not touch the others. Every assignment declares `principal_type = "ServicePrincipal"`, which avoids failures caused by replication delays of a freshly created identity.

## Federated identity credentials

The defaults fit GitHub Actions: issuer `https://token.actions.githubusercontent.com` and audience `api://AzureADTokenExchange`. The `subject` must match the token exactly; wildcards are not supported on managed identities.

| Workflow runs on | Subject |
| --- | --- |
| a branch | `repo:<owner>/<repo>:ref:refs/heads/<branch>` |
| a pull request | `repo:<owner>/<repo>:pull_request` |
| an environment | `repo:<owner>/<repo>:environment:<name>` |

Azure does not support creating several federated credentials of the same identity at the same time. If the first apply of an identity with more than one credential fails with a conflict, run it again or apply with `-parallelism=1`.

## Resource provider

Set `register_resource_provider = true` to register `Microsoft.ManagedIdentity` in the subscription of the passed provider. Registration belongs to the subscription, not to the identity, so enable it for at most one instance per subscription.

## Requirements

| Name      | Version |
| --------- | ------- |
| terraform | ~> 1.0  |
| azurerm   | ~> 5.0  |

## Inputs

| Name | Description | Type | Default | Required |
| --- | --- | --- | --- | :---: |
| `name` | Name of the identity. | `string` | n/a | yes |
| `resource_group_name` | Name of the resource group. | `string` | n/a | yes |
| `location` | Azure region. | `string` | n/a | yes |
| `register_resource_provider` | Register `Microsoft.ManagedIdentity` in the subscription. | `bool` | `false` | no |
| `role_assignments` | Map of `scope` and `role_definition_name`. | `map(object)` | `{}` | no |
| `federated_identity_credentials` | Map of `subject`, optional `issuer` and `audiences`. | `map(object)` | `{}` | no |
| `tags` | Tags for the identity. | `map(string)` | `{}` | no |

## Outputs

| Name | Description |
| --- | --- |
| `id` | Resource ID of the identity. |
| `name` | Name of the identity. |
| `client_id` | Client ID (application ID). |
| `principal_id` | Principal ID (object ID), used for role assignments. |
| `tenant_id` | ID of the Microsoft Entra tenant. |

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

Run `terraform fmt -recursive`, `terraform validate` and `terraform test` before opening a PR.
