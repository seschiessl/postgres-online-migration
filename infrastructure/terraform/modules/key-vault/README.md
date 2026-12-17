# tf-module-az-key-vault

Terraform module that creates an Azure Key Vault with RBAC authorization, plus optional role assignments, network rules, a private endpoint and diagnostic settings.

## Usage

```hcl
module "key_vault" {
  source = "git::https://github.com/seschiessl/tf-module-az-key-vault.git?ref=v0.1.0"

  name                = "kv-example-0123abcd"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"
  tenant_id           = data.azurerm_client_config.current.tenant_id

  role_assignments = {
    deployer = {
      principal_id         = data.azurerm_client_config.current.object_id
      role_definition_name = "Key Vault Secrets Officer"
    }
  }
}
```

See [`examples/basic`](examples/basic) for a complete example.

The vault always uses Azure RBAC (no access policies). Data plane access, such as reading and writing secrets, needs a role like `Key Vault Secrets Officer` or `Key Vault Secrets User`; the `Owner` role does not grant it. Secrets, keys and certificates are not managed by this module.

## Private endpoint

Set `private_endpoint` to create an endpoint for the `vault` sub-resource. The subnet and the `privatelink.vaultcore.azure.net` private DNS zone are not created by this module; pass the zone ID in `private_dns_zone_ids` to register the DNS records.

```hcl
  private_endpoint = {
    subnet_id            = azurerm_subnet.private_endpoints.id
    private_dns_zone_ids = [azurerm_private_dns_zone.key_vault.id]
  }

  # Only reachable through the private endpoint.
  public_network_access_enabled = false
```

A private endpoint alone does not restrict anything; set `public_network_access_enabled = false` (or `network_acls` with `default_action = "Deny"`) to close the public path. Terraform then needs a network path to the vault to manage secrets.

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
| [azurerm_key_vault.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/key_vault) | resource |
| [azurerm_monitor_diagnostic_setting.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/monitor_diagnostic_setting) | resource |
| [azurerm_private_endpoint.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/private_endpoint) | resource |
| [azurerm_role_assignment.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/role_assignment) | resource |

## Inputs

| Name | Description | Type | Default | Required |
|------|-------------|------|---------|:--------:|
| diagnostics\_enabled | Whether to create the diagnostic setting. If null, it is created when log\_analytics\_workspace\_id is set. Set it explicitly when the workspace is created in the same configuration, because Terraform cannot count the setting by a value that is unknown until apply. | `bool` | `null` | no |
| location | Azure region in which the key vault is created. | `string` | n/a | yes |
| log\_analytics\_workspace\_id | ID of a Log Analytics workspace that receives the audit logs and metrics of the key vault. If null, no diagnostic setting is created. If the workspace is created in the same configuration, also set diagnostics\_enabled: whether a null value is passed is unknown until the workspace exists. | `string` | `null` | no |
| name | Name of the key vault (3-24 characters, letters, digits and hyphens, globally unique). | `string` | n/a | yes |
| network\_acls | Network rules of the key vault. If null, no network rules are configured. | <pre>object({<br/>    default_action             = optional(string, "Allow")<br/>    bypass                     = optional(string, "AzureServices")<br/>    ip_rules                   = optional(set(string), [])<br/>    virtual_network_subnet_ids = optional(set(string), [])<br/>  })</pre> | `null` | no |
| private\_endpoint | Private endpoint for the key vault. The subnet and the privatelink.vaultcore.azure.net private DNS zone are not created by this module. If null, no private endpoint is created. | <pre>object({<br/>    subnet_id            = string<br/>    private_dns_zone_ids = optional(list(string), [])<br/>    name                 = optional(string)<br/>  })</pre> | `null` | no |
| public\_network\_access\_enabled | Whether the key vault is reachable over the public network. Set to false together with a private endpoint; Terraform then needs a network path to the vault to manage its data plane. | `bool` | `true` | no |
| purge\_protection\_enabled | Whether purge protection is enabled. Once enabled, it cannot be disabled again. | `bool` | `false` | no |
| resource\_group\_name | Name of the resource group in which the key vault is created. | `string` | n/a | yes |
| role\_assignments | Role assignments on the key vault, keyed by an arbitrary static name. For example "Key Vault Secrets Officer" or "Key Vault Secrets User". | <pre>map(object({<br/>    principal_id         = string<br/>    role_definition_name = string<br/>    principal_type       = optional(string)<br/>  }))</pre> | `{}` | no |
| sku\_name | SKU of the key vault. | `string` | `"standard"` | no |
| soft\_delete\_retention\_days | Number of days that deleted items are retained (7-90). Cannot be changed after the key vault is created. | `number` | `7` | no |
| tags | Tags to assign to the key vault and the resources created for it. | `map(string)` | `{}` | no |
| tenant\_id | ID of the Microsoft Entra tenant that is used for authenticating requests to the key vault. | `string` | n/a | yes |

## Outputs

| Name | Description |
|------|-------------|
| id | ID of the key vault. |
| name | Name of the key vault. |
| private\_endpoint\_id | ID of the private endpoint, or null if none was created. |
| vault\_uri | URI of the key vault, used to access its data plane. |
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
