# tf-module-az-virtual-network

Terraform module that creates an Azure virtual network with subnets and network security groups, and associates them.

## Usage

```hcl
module "virtual_network" {
  source = "git::https://github.com/seschiessl/tf-module-az-virtual-network.git?ref=v0.1.0"

  name                = "vnet-example-gerwestce"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"
  address_space       = ["10.10.0.0/16"]

  network_security_groups = {
    nsg-router-example-gerwestce = {
      security_rules = {
        AllowTailscaleDirect = {
          priority                   = 100
          direction                  = "Inbound"
          access                     = "Allow"
          protocol                   = "Udp"
          source_port_range          = "*"
          destination_port_range     = "41641"
          source_address_prefix      = "Internet"
          destination_address_prefix = "*"
        }
      }
    }
  }

  subnets = {
    snet-router = {
      address_prefixes       = ["10.10.0.0/24"]
      network_security_group = "nsg-router-example-gerwestce"
    }
  }
}
```

See [`examples/basic`](examples/basic) for a complete example.

## Design

- Subnets and network security groups are maps keyed by their name, so adding or removing an entry never touches the others.
- A subnet is associated with a network security group by naming its key in `network_security_group`.
- Security rules are defined inline on the network security group. Rules that other Terraform configurations add as separate `azurerm_network_security_rule` resources would be removed again on the next apply, so manage all rules of a group in one place.
- Default outbound access is disabled on every subnet (`default_outbound_access_enabled = false`) because Azure is retiring it. Give workloads an explicit outbound path such as a public IP or a NAT gateway, or set it to `true` per subnet.
- Route tables, peerings, private DNS zones and public IPs are not part of this module.

## Requirements

| Name      | Version |
| --------- | ------- |
| terraform | ~> 1.0  |
| azurerm   | ~> 5.0  |

## Inputs

| Name | Description | Type | Default | Required |
| --- | --- | --- | --- | :---: |
| `name` | Name of the virtual network. | `string` | n/a | yes |
| `resource_group_name` | Name of the resource group. | `string` | n/a | yes |
| `location` | Azure region. | `string` | n/a | yes |
| `address_space` | Address space in CIDR notation. | `list(string)` | n/a | yes |
| `dns_servers` | Custom DNS servers. `null` uses the Azure-provided DNS. | `list(string)` | `null` | no |
| `network_security_groups` | Map of network security groups, each with a map of `security_rules`. | `map(object)` | `{}` | no |
| `subnets` | Map of subnets with `address_prefixes`, `default_outbound_access_enabled`, `private_endpoint_network_policies`, `service_endpoints`, `network_security_group` and `delegation`. | `map(object)` | `{}` | no |
| `tags` | Tags for the virtual network and the network security groups. | `map(string)` | `{}` | no |

## Outputs

| Name | Description |
| --- | --- |
| `id` | ID of the virtual network. |
| `name` | Name of the virtual network. |
| `address_space` | Address space of the virtual network. |
| `subnet_ids` | IDs of the subnets, keyed by name. |
| `network_security_group_ids` | IDs of the network security groups, keyed by name. |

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
