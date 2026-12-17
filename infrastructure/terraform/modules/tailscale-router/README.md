# tf-module-az-tailscale-router

Terraform module that runs a [Tailscale subnet router](https://tailscale.com/kb/1019/subnets) on an Azure Linux VM, so that a virtual network becomes reachable from the tailnet without any inbound port except Tailscale's WireGuard port.

It creates the VM with a managed identity, its network interface and an optional public IP, a single-use Tailscale auth key, the Key Vault secret that holds the key and the role assignment that lets the VM read it.

## Usage

```hcl
module "router" {
  source = "git::https://github.com/seschiessl/tf-module-az-tailscale-router.git?ref=v0.1.0"

  name                = "router-proto-source-gerwestce"
  resource_group_name = "rg-proto-source-gerwestce"
  location            = "germanywestcentral"

  subnet_id         = module.virtual_network.subnet_ids["snet-router"]
  key_vault_id      = module.key_vault.id
  key_vault_uri     = module.key_vault.vault_uri
  advertised_routes = module.virtual_network.address_space
  tailscale_tags    = ["tag:az-proto-source"]

  admin_ssh_public_key = var.admin_ssh_public_key
}
```

See [`examples/basic`](examples/basic) for a complete example.

## How it works

1. Terraform creates a single-use, preauthorized auth key with the `tailscale` provider and stores it as a Key Vault secret.
2. The VM boots with a cloud-init script. The script reads the secret with the VM's managed identity (retrying while the role assignment propagates) and runs `tailscale up` with the advertised routes. The key never touches the VM's disk or its custom data.
3. Peers connect directly over WireGuard through the public IP, or through relays if the port is closed.

## What you need to provide

- **Subnet and network security group.** To allow direct connections, the network security group of the subnet should allow inbound UDP 41641 from the internet. [tf-module-az-virtual-network](/infrastructure/terraform/modules/virtual-network) can create both.
- **Key vault.** It must use Azure RBAC, and the identity that runs Terraform needs a role that can write secrets, such as `Key Vault Secrets Officer`. Grant the role outside this module and make this module depend on it. Do not grant the VM its access inside the key vault module: the VM depends on the secret, so that would create a dependency cycle. This module grants it.
- **Tailnet policy.** Define the tags in `tagOwners`, auto-approve the advertised routes in `autoApprovers` and, for Tailscale SSH, allow the tag in the `ssh` section.
- **Tailscale credentials.** Configure the `tailscale` provider through the environment. A pipeline should use a federated identity (workload identity federation, no secret) with the `auth_keys` scope that owns the tags, through `TAILSCALE_OAUTH_CLIENT_ID` and `TAILSCALE_AUDIENCE`; a run from a workstation can use a personal API access token (`TAILSCALE_API_KEY`), which expires on its own. An OAuth client with `TAILSCALE_OAUTH_CLIENT_SECRET` also works, but its secret does not expire.

## Re-enrolling the router

Changing the auth key replaces the VM, because the key is only read on first boot. To enrol on purpose, for example after you deleted the machine from the tailnet, change `enrollment_generation`, for example from `"1"` to `"2"`. That replaces the key, the secret and the VM together and works through a pipeline. From the command line the same can be done with:

```bash
terraform apply -replace='module.router.terraform_data.enrollment'
```

## DNS for private zones (two environments, one tailnet)

A subnet router can advertise Azure's DNS resolver (`168.63.129.16/32`) so that the tailnet resolves the private DNS zones of the virtual network (split DNS). Every virtual network has its own view of the private zones, and the address is the same everywhere: with two routers in two networks the tailnet picks one of them for the route, and names of the other network do not resolve. Set `private_ip_address` and `dns_forwarder_enabled = true` instead of advertising the resolver: the router then runs dnsmasq on its fixed address and forwards to Azure's resolver, and the name server entry of the tailnet is that address (reached through the route of the virtual network, so each domain asks the router of its own network).

```hcl
module "router" {
  # ...
  private_ip_address    = "10.20.0.4"
  dns_forwarder_enabled = true
  advertised_routes     = ["10.20.0.0/16"]
}
```

The network security group of the subnet has to let the virtual network reach the address on port 53 (the default rule does), and the tailnet policy has to allow DNS to the address.

## Tailscale version

Tailscale is installed from its signed apt repository for Ubuntu in the exact version of `tailscale_version`, and the package is held. The signing key is part of the module (`templates/tailscale-apt-key.asc`) and is not downloaded at boot. Because cloud-init only runs on first boot, a new version replaces the VM; re-enrolling comes with it, so the router is off the tailnet for a few minutes.

## Moving an existing router into the module

The rendered cloud-init script is identical to the standalone version, so the VM is not replaced. Move the existing resources with `moved` blocks, for example:

```hcl
moved {
  from = azurerm_linux_virtual_machine.router
  to   = module.router.azurerm_linux_virtual_machine.this
}
```

Do the same for `azurerm_network_interface.router`, `azurerm_public_ip.router`, `tailscale_tailnet_key.router` (to `tailscale_tailnet_key.this`), `terraform_data.router_enrollment` (to `terraform_data.enrollment`), `azurerm_key_vault_secret.tailscale_auth_key` (to `azurerm_key_vault_secret.auth_key`) and `azurerm_role_assignment.router_key_vault_secrets_user` (to `azurerm_role_assignment.key_vault_secrets_user`). Run a plan first and check that no resource is replaced.

<!-- BEGIN_TF_DOCS -->
## Requirements

| Name | Version |
|------|---------|
| terraform | ~> 1.0 |
| azurerm | ~> 5.0 |
| tailscale | ~> 0.29 |

## Providers

| Name | Version |
|------|---------|
| azurerm | ~> 5.0 |
| tailscale | ~> 0.29 |
| terraform | n/a |

## Resources

| Name | Type |
|------|------|
| [azurerm_key_vault_secret.auth_key](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/key_vault_secret) | resource |
| [azurerm_linux_virtual_machine.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/linux_virtual_machine) | resource |
| [azurerm_network_interface.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/network_interface) | resource |
| [azurerm_public_ip.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/public_ip) | resource |
| [azurerm_role_assignment.key_vault_secrets_user](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/role_assignment) | resource |
| [tailscale_tailnet_key.this](https://registry.terraform.io/providers/tailscale/tailscale/latest/docs/resources/tailnet_key) | resource |
| [terraform_data.enrollment](https://registry.terraform.io/providers/hashicorp/terraform/latest/docs/resources/data) | resource |

## Inputs

| Name | Description | Type | Default | Required |
|------|-------------|------|---------|:--------:|
| admin\_ssh\_public\_key | SSH public key of the administrator account. SSH is not exposed, access goes through Tailscale SSH. | `string` | n/a | yes |
| admin\_username | Name of the administrator account of the VM. | `string` | `"azureuser"` | no |
| advertised\_routes | CIDR blocks the router advertises to the tailnet. They must be approved in the tailnet policy, for example with autoApprovers, and must not overlap with any other network reachable through the tailnet. | `list(string)` | n/a | yes |
| auth\_key\_expiry | Seconds until the single-use auth key expires. The VM consumes it on its first boot. | `number` | `86400` | no |
| dns\_forwarder\_enabled | Whether the router answers DNS queries on its private IP address (dnsmasq) and forwards them to Azure's resolver (168.63.129.16). Every virtual network has its own view of the private DNS zones, so with two routers in two networks the tailnet cannot ask Azure's resolver through both: a name server entry that points at this address (reached through the route of the virtual network) asks the router of the right network. Needs private\_ip\_address. | `bool` | `false` | no |
| enrollment\_generation | Change this value to re-enrol the router on purpose, for example after you deleted the machine from the tailnet. It replaces the auth key, the secret and the VM together. | `string` | `"1"` | no |
| hostname | Hostname of the VM and name of the machine in the tailnet. Defaults to the name of the router. | `string` | `null` | no |
| key\_vault\_id | ID of the key vault that stores the auth key. The deployer needs permission to write secrets, for example Key Vault Secrets Officer. This module grants the VM the Key Vault Secrets User role on the vault. | `string` | n/a | yes |
| key\_vault\_uri | URI of the key vault, for example https://kv-example.vault.azure.net/. | `string` | n/a | yes |
| location | Azure region in which the router is created. | `string` | n/a | yes |
| name | Name of the router. The resources are named vm-<name>, nic-<name> and pip-<name>, and the default hostname is <name>. | `string` | n/a | yes |
| os\_disk\_storage\_account\_type | Storage type of the OS disk. | `string` | `"StandardSSD_LRS"` | no |
| private\_ip\_address | Fixed private IP address of the router in its subnet. Dynamic if null. Needed for dns\_forwarder\_enabled, and handy for a name server entry of the tailnet that points at the router. | `string` | `null` | no |
| public\_ip\_enabled | Whether the router gets a static public IP. Without one, it needs another outbound path, such as a NAT gateway, to reach the Tailscale coordination server, and peers can only connect to it through relays. | `bool` | `true` | no |
| resource\_group\_name | Name of the resource group in which the router is created. | `string` | n/a | yes |
| secret\_name | Name of the key vault secret that holds the auth key. | `string` | `"tailscale-auth-key"` | no |
| source\_image\_reference | Image of the VM. It must be Ubuntu, because the cloud-init script installs Tailscale from its apt repository for Ubuntu. | <pre>object({<br/>    publisher = string<br/>    offer     = string<br/>    sku       = string<br/>    version   = optional(string, "latest")<br/>  })</pre> | <pre>{<br/>  "offer": "ubuntu-24_04-lts",<br/>  "publisher": "Canonical",<br/>  "sku": "server",<br/>  "version": "latest"<br/>}</pre> | no |
| subnet\_id | ID of the subnet the router is placed in. The subnet and its network security group are not created by this module. | `string` | n/a | yes |
| tags | Tags to assign to the Azure resources created for the router. | `map(string)` | `{}` | no |
| tailscale\_accept\_dns | Whether the router accepts the DNS configuration of the tailnet. | `bool` | `false` | no |
| tailscale\_ssh\_enabled | Whether Tailscale SSH is enabled on the router. The tailnet policy must allow it in its ssh section. | `bool` | `true` | no |
| tailscale\_tags | Tailscale tags applied to the router, for example ["tag:az-proto-source"]. They must be defined in the tagOwners of the tailnet policy and the OAuth client of the tailscale provider must be allowed to use them. | `set(string)` | n/a | yes |
| tailscale\_version | Exact version of the Tailscale package, as listed in https://pkgs.tailscale.com/stable/ubuntu/dists/noble/main/binary-amd64/Packages. The package is held at this version. Changing it replaces the VM, because the script only runs on first boot. | `string` | `"1.104.7"` | no |
| vm\_size | Size of the VM. | `string` | `"Standard_B2ts_v2"` | no |

## Outputs

| Name | Description |
|------|-------------|
| principal\_id | Principal ID of the managed identity of the VM. |
| private\_ip\_address | Private IP address of the router. |
| public\_ip\_address | Public IP address of the router, or null if public\_ip\_enabled is false. It carries outbound traffic and direct WireGuard connections. |
| secret\_id | ID of the key vault secret that holds the auth key. |
| vm\_id | ID of the router VM. |
| vm\_name | Name of the router VM. |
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
