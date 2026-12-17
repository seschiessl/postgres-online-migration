# tf-module-az-postgresql-flexible-server

Terraform module that creates an Azure Database for PostgreSQL flexible server for a prototype: the cheapest size, **private access only** and **Microsoft Entra ID only**. It creates the server, its Entra administrators, databases and server parameters. The network (a delegated subnet, a private DNS zone linked to the virtual network) is passed in.

## Usage

```hcl
module "postgresql" {
  source = "git::https://github.com/seschiessl/tf-module-az-postgresql-flexible-server.git?ref=v0.1.0"

  name                = "psql-example-gerwestce"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"
  tenant_id           = data.azurerm_client_config.current.tenant_id

  delegated_subnet_id = module.virtual_network.subnet_ids["snet-postgresql"]
  private_dns_zone_id = azurerm_private_dns_zone.postgresql.id

  administrators = {
    me = {
      object_id      = "00000000-0000-0000-0000-000000000000"
      principal_name = "admin@example.com"
      principal_type = "User"
    }
  }

  databases = { app = {} }
}
```

See [`examples/basic`](examples/basic) for a complete example with the network.

## Secure by default

- **No public endpoint.** The server lives in a subnet delegated to the service (VNet integration) and has no private endpoint either, so there is nothing to pay for and nothing to expose. Whether a server is private or public cannot be changed after it exists.
- **No password.** Password authentication is switched off and only Microsoft Entra ID can sign in. There is no administrator password, so none ends up in the state. Applications use the token of a workload identity.

## What it does not do

- **Roles in the database.** The role of an application (for the workload identity of a pod) is created inside the database, connected to the **`postgres`** database as an Entra administrator: `SELECT * FROM pgaadauth_create_principal('<identity name>', false, false);` (the function does not exist in other databases), then the grants are made in the database of the application. An ARM resource cannot do that, and Terraform of a pipeline would need a connection to the database. A member of an administrator **group** signs in with the name of the group as the user and their own token as the password; a user or service principal administrator signs in with its own name.
- **High availability, read replicas, geo-redundant backups.** Not offered, on purpose: this is a prototype module.

## Backups

Automated backups cannot be switched off, the shortest retention is 7 days (`backup_retention_days`, 7 to 35). Their storage is included in the price up to the size of the provisioned storage, so the minimum costs nothing extra.

## Cost

The default is `B_Standard_B1ms` (burstable, 1 vCore, 2 GiB) with 32 GiB of storage, about 17 EUR a month in Germany West Central. A server can be stopped to stop paying for the compute (the storage is still billed); Azure starts a stopped server again by itself after 7 days.

<!-- BEGIN_TF_DOCS -->
## Requirements

| Name | Version |
|------|---------|
| terraform | ~> 1.0 |
| azurerm | ~> 5.0 |

## Providers

| Name | Version |
|------|---------|
| azurerm | 5.14.0 |

## Resources

| Name | Type |
|------|------|
| [azurerm_postgresql_flexible_server.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/postgresql_flexible_server) | resource |
| [azurerm_postgresql_flexible_server_active_directory_administrator.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/postgresql_flexible_server_active_directory_administrator) | resource |
| [azurerm_postgresql_flexible_server_configuration.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/postgresql_flexible_server_configuration) | resource |
| [azurerm_postgresql_flexible_server_database.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/postgresql_flexible_server_database) | resource |
| [azurerm_resource_provider_registration.postgresql](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/resource_provider_registration) | resource |

## Inputs

| Name | Description | Type | Default | Required |
|------|-------------|------|---------|:--------:|
| administrators | Microsoft Entra administrators of the server, keyed by an arbitrary static name. principal\_name is the name that signs in: the user principal name of a user, the name of a group or of a service principal. principal\_type is User, Group or ServicePrincipal. The roles of applications are created in the database afterwards (pgaadauth\_create\_principal), that is not something an ARM resource can do. | <pre>map(object({<br/>    object_id      = string<br/>    principal_name = string<br/>    principal_type = string<br/>  }))</pre> | `{}` | no |
| auto\_grow\_enabled | Whether the storage grows by itself when it is almost full. Off by default, so that the cost cannot grow unnoticed. Storage cannot be made smaller again. | `bool` | `false` | no |
| backup\_retention\_days | Days of point-in-time restore. Automated backups cannot be switched off, 7 is the minimum. Their storage is included in the price up to the size of the provisioned storage. | `number` | `7` | no |
| configurations | Server parameters, for example { "azure.extensions" = "pg\_trgm,uuid-ossp" } to allow extensions. | `map(string)` | `{}` | no |
| databases | Databases to create, keyed by name. | <pre>map(object({<br/>    charset   = optional(string, "UTF8")<br/>    collation = optional(string, "en_US.utf8")<br/>  }))</pre> | `{}` | no |
| delegated\_subnet\_id | ID of the subnet of the server. It has to be delegated to Microsoft.DBforPostgreSQL/flexibleServers and holds nothing but the server. The server gets no public endpoint. | `string` | n/a | yes |
| location | Azure region in which the server is created. | `string` | n/a | yes |
| maintenance\_window | Window of the monthly maintenance, in UTC (day\_of\_week 0 is Sunday). null lets Azure choose. | <pre>object({<br/>    day_of_week  = optional(number, 0)<br/>    start_hour   = optional(number, 0)<br/>    start_minute = optional(number, 0)<br/>  })</pre> | `null` | no |
| name | Name of the server. It is part of the host name and must be unique across Azure: 3-63 lowercase letters, digits and hyphens, starting and ending with a letter or digit. | `string` | n/a | yes |
| postgresql\_version | Major version of PostgreSQL. Upgrading in place is possible later and causes downtime, downgrading recreates the server. | `string` | `"18"` | no |
| private\_dns\_zone\_id | ID of the private DNS zone in which the server registers its name. Its name has to end with .postgres.database.azure.com, and the zone has to be linked to the virtual network of the subnet before the server is created. | `string` | n/a | yes |
| register\_resource\_provider | Whether to register the Microsoft.DBforPostgreSQL resource provider in the subscription of the passed azurerm provider. Registration is a property of the subscription, so enable it for at most one instance of this module per subscription and not at all if the provider is registered elsewhere. | `bool` | `false` | no |
| resource\_group\_name | Name of the resource group in which the server is created. | `string` | n/a | yes |
| sku\_name | Compute size: tier and size, for example "B\_Standard\_B1ms" (burstable, 1 vCore, 2 GiB, the cheapest), "GP\_Standard\_D2s\_v3" or "MO\_Standard\_E2s\_v3". | `string` | `"B_Standard_B1ms"` | no |
| storage\_mb | Size of the storage in MiB, 32768 (32 GiB) is the smallest. It can only be increased. | `number` | `32768` | no |
| storage\_tier | Performance tier of the storage (P4, P6, ...). null takes the default of the size, P4 for 32 GiB. | `string` | `null` | no |
| tags | Tags to assign to the server. | `map(string)` | `{}` | no |
| tenant\_id | ID of the Microsoft Entra tenant that signs the users in. | `string` | n/a | yes |
| zone | Availability zone of the server, used when the server is created. null lets Azure choose (the choice is kept, later changes of this input are ignored: a single node does not move). | `string` | `null` | no |

## Outputs

| Name | Description |
|------|-------------|
| database\_names | Names of the databases that the module created. |
| fqdn | Host name of the server. It resolves to a private address in the delegated subnet, through the private DNS zone. |
| id | Resource ID of the server. |
| name | Name of the server. |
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
