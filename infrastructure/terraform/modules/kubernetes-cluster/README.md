# tf-module-az-kubernetes-cluster

Terraform module that creates a small, secure and cheap Azure Kubernetes Service (AKS) cluster for a prototype: a private API server, Microsoft Entra ID as the only way to sign in, Azure RBAC for Kubernetes, Azure CNI Overlay with Cilium network policies, workload identity, and automatic patch and node image upgrades. It is not highly available: one node pool, by default with one node, in the Free tier.

## Usage

```hcl
module "kubernetes_cluster" {
  source = "git::https://github.com/seschiessl/tf-module-az-kubernetes-cluster.git?ref=v0.1.0"

  name                = "aks-example-gerwestce"
  resource_group_name = "rg-example-gerwestce"
  location            = "germanywestcentral"
  tenant_id           = data.azurerm_client_config.current.tenant_id
  identity_id         = azurerm_user_assigned_identity.cluster.id
  subnet_id           = azurerm_subnet.aks.id

  default_node_pool = {
    vm_size = "Standard_B2ls_v2"
  }

  role_assignments = {
    admin = {
      principal_id         = data.azurerm_client_config.current.object_id
      role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
    }
  }
}
```

See [`examples/basic`](examples/basic) for a complete example with the network, the identity and its role.

## Secure by default

- **Private API server.** It is only reachable through a private endpoint in the subnet of the nodes. The public DNS name of the cluster still exists and resolves to that private IP (`private_cluster_public_fqdn_enabled`), so a client that can route to the subnet, for example through a Tailscale subnet router, needs no special DNS. A public API server needs `authorized_ip_ranges`, otherwise the plan fails.

  **Kubeconfig.** With the default `private_dns_zone = "System"`, `az aks get-credentials` writes the *private* name of the API server into the kubeconfig, which only resolves inside the virtual network. Use `--public-fqdn` to write the public name instead. With `private_dns_zone = "None"` there is no private name, so a plain `az aks get-credentials` works. The trade-off: without the zone, the nodes also resolve the API server through its public DNS name (which points to the private IP), and changing the setting replaces the cluster, so decide before anything is deployed.
- **Microsoft Entra ID only.** Local accounts are disabled, so there is no kubeconfig with a client certificate. Authorization is Azure RBAC for Kubernetes: grant `Azure Kubernetes Service RBAC Cluster Admin`, `... Admin`, `... Writer` or `... Reader` with `role_assignments`. Whoever fetches the kubeconfig needs `Azure Kubernetes Service Cluster User Role` (Owner on the subscription covers it). Use [kubelogin](https://azure.github.io/kubelogin/) or the Azure CLI to sign in.
- **Network policies.** Azure CNI Overlay with the Cilium data plane enforces Kubernetes `NetworkPolicy`. Pods get addresses from `pod_cidr`, which is not part of the virtual network and not routed to it: pods are only reachable through services.
- **Workload identity.** The OIDC issuer and workload identity are on, so pods can use a federated credential instead of a secret.
- **Image pulls without a secret.** The kubelet identity gets `AcrPull` on the registries of `container_registry_ids`.
- **Upgrades.** The latest patch of `kubernetes_version` and the weekly node image are installed in `maintenance_window`. A new minor version is a deliberate change of `kubernetes_version`.
- Nodes run Azure Linux, have no public IP, and unused images are cleaned up.

## Cost

The Free tier has no charge for the control plane and no SLA. What costs money is what the cluster uses: the nodes, their disks, the Standard Load Balancer with its public IP for egress (`outbound_type = "loadBalancer"`), and the private endpoint of the API server. Container Insights and Microsoft Defender are not enabled because their ingestion is billed; only the admin audit log and the Microsoft Entra sign-in log go to the workspace of `log_analytics_workspace_id`.

## Things to know

- **The subnet and the role come first.** The identity needs `Network Contributor` on `subnet_id` before the cluster is created, so make the module depend on that role assignment.
- **Overlay ranges must not overlap** with the virtual network, with each other, or with a network that is connected to it (a VPN, a peering, a Tailscale route). They are `pod_cidr` and `service_cidr`.
- **VM sizes can be restricted.** A subscription may not be allowed to use a size in a region even if it has quota. Check with `az vm list-skus -l <region> --all true` for restrictions of type `Location` before choosing `vm_size`.
- **Zones.** Leave `zones` unset unless the size is available in all of them.
- **Resizing the VM** replaces the pool through `temporary_name_for_rotation`, with a surge node, so quota for one more node is needed during upgrades and resizes.
- **A stopped cluster cannot be updated.** `az aks stop` frees the nodes, but Terraform cannot change a stopped cluster. Start it before an apply.
- Node auto-provisioning is off (`Manual`): the pool is the one that is declared.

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
| [azurerm_kubernetes_cluster.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/kubernetes_cluster) | resource |
| [azurerm_monitor_diagnostic_setting.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/monitor_diagnostic_setting) | resource |
| [azurerm_role_assignment.acr_pull](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/role_assignment) | resource |
| [azurerm_role_assignment.this](https://registry.terraform.io/providers/hashicorp/azurerm/latest/docs/resources/role_assignment) | resource |

## Inputs

| Name | Description | Type | Default | Required |
|------|-------------|------|---------|:--------:|
| admin\_group\_object\_ids | Object IDs of Microsoft Entra groups that are cluster admins. Not needed with Azure RBAC for Kubernetes, which is always on: grant the roles of Azure Kubernetes Service RBAC with role\_assignments instead. | `set(string)` | `[]` | no |
| authorized\_ip\_ranges | IP ranges that may reach a public API server. Required if private\_cluster\_enabled is false, ignored for private clusters. | `set(string)` | `[]` | no |
| automatic\_upgrade\_channel | Channel of the automatic Kubernetes upgrade: "patch" (latest patch of the minor version in kubernetes\_version), "stable", "rapid", "node-image" or "none". | `string` | `"patch"` | no |
| container\_registry\_ids | Resource IDs of container registries, keyed by an arbitrary static name. The kubelet identity of the cluster gets the role AcrPull on each of them, so that nodes pull images without a secret. | `map(string)` | `{}` | no |
| default\_node\_pool | The only node pool of the cluster. AKS needs a system pool. With only\_critical\_addons\_enabled = false, workloads run on it too, which is what a single-node prototype needs. Set min\_count and max\_count to enable the cluster autoscaler, node\_count is then ignored. Resizing the VM replaces the pool through temporary\_name\_for\_rotation. | <pre>object({<br/>    vm_size                      = string<br/>    name                         = optional(string, "system")<br/>    node_count                   = optional(number, 1)<br/>    min_count                    = optional(number)<br/>    max_count                    = optional(number)<br/>    os_sku                       = optional(string, "AzureLinux")<br/>    os_disk_size_gb              = optional(number, 32)<br/>    os_disk_type                 = optional(string, "Managed")<br/>    max_pods                     = optional(number, 110)<br/>    zones                        = optional(set(string))<br/>    only_critical_addons_enabled = optional(bool, false)<br/>    max_surge                    = optional(string, "10%")<br/>    temporary_name_for_rotation  = optional(string, "systemtmp")<br/>  })</pre> | n/a | yes |
| diagnostics\_enabled | Whether to create the diagnostic setting. If null, it is created when log\_analytics\_workspace\_id is set. Set it explicitly when the workspace is created in the same configuration, because Terraform cannot count the setting by a value that is unknown until apply. | `bool` | `null` | no |
| dns\_prefix | DNS prefix of the API server. Defaults to the name of the cluster. | `string` | `null` | no |
| dns\_service\_ip | IP address of the cluster DNS service. It is inside service\_cidr and not the first address of it. | `string` | `"10.245.0.10"` | no |
| identity\_id | Resource ID of the user-assigned identity of the cluster. It needs the role Network Contributor on the subnet of the node pool, which has to exist before the cluster is created. The kubelet identity is created by AKS. | `string` | n/a | yes |
| key\_vault\_secrets\_provider\_enabled | Whether to enable the Azure Key Vault provider for the Secrets Store CSI driver, which mounts secrets from a key vault into pods. | `bool` | `false` | no |
| kubernetes\_version | Minor version of Kubernetes, for example "1.36". The patch version is chosen by AKS and kept current by automatic\_upgrade\_channel. Moving to the next minor version is a deliberate change of this value. | `string` | `"1.36"` | no |
| location | Azure region in which the cluster is created. | `string` | n/a | yes |
| log\_analytics\_workspace\_id | ID of a Log Analytics workspace that receives the admin audit log (kube-audit-admin) and the Microsoft Entra sign-in log (guard) of the cluster. These are small. The verbose kube-audit category and Container Insights are not used, because their ingestion costs money. | `string` | `null` | no |
| maintenance\_window | Weekly window in which automatic Kubernetes and node image upgrades may run. | <pre>object({<br/>    day_of_week = optional(string, "Sunday")<br/>    start_time  = optional(string, "02:00")<br/>    utc_offset  = optional(string, "+00:00")<br/>    duration    = optional(number, 4)<br/>  })</pre> | `{}` | no |
| name | Name of the AKS cluster (1-63 characters, letters, digits, hyphens and underscores, starting and ending with a letter or digit). | `string` | n/a | yes |
| node\_os\_upgrade\_channel | Channel of the node OS upgrade: "NodeImage" (the weekly node image), "SecurityPatch", "Unmanaged" or "None". | `string` | `"NodeImage"` | no |
| node\_resource\_group | Name of the resource group that AKS creates for the nodes, the load balancer and the disks. If null, AKS names it MC\_<resource group>\_<name>\_<location>. | `string` | `null` | no |
| outbound\_type | How the nodes reach the internet: "loadBalancer" (a Standard Load Balancer and a public IP created by AKS) or "userAssignedNATGateway" (a NAT gateway on the subnet that the caller creates). | `string` | `"loadBalancer"` | no |
| pod\_cidr | Address range of the pods (Azure CNI Overlay). It is not part of the virtual network and must not overlap with it, with a peered or connected network or with the service range. Each node takes a /24 from it. | `string` | `"10.244.0.0/16"` | no |
| private\_cluster\_enabled | Whether the API server is only reachable through a private endpoint in the subnet of the nodes. The private endpoint is billed. You need a network path to the subnet to use kubectl, for example a VPN or a Tailscale subnet router. | `bool` | `true` | no |
| private\_cluster\_public\_fqdn\_enabled | Whether a public DNS name that resolves to the private IP of the API server exists next to the private one. It does not open a public endpoint, but lets clients that do not use the private DNS zone resolve the API server. Only used for private clusters. | `bool` | `true` | no |
| private\_dns\_zone | Private DNS zone of a private cluster: "System" (AKS creates a zone in the node resource group; `az aks get-credentials` then writes the private name, which only resolves inside the virtual network, into the kubeconfig, unless it is run with --public-fqdn), "None" (no zone; the API server only has its public DNS name, which resolves to the private IP, so a plain `az aks get-credentials` works from any client that can route to it) or the resource ID of a private DNS zone of your own. "None" needs private\_cluster\_public\_fqdn\_enabled. A zone of your own has to be named privatelink.<region>.azmk8s.io or <subzone>.privatelink.<region>.azmk8s.io, and the identity of the cluster needs the role Private DNS Zone Contributor on it (and the zone has to be linked to the virtual network of the cluster). Its name is a fixed domain, so a tailnet can send exactly the names of this cluster to the right name server (split DNS). Changing it replaces the cluster. | `string` | `"System"` | no |
| resource\_group\_name | Name of the resource group in which the cluster is created. | `string` | n/a | yes |
| role\_assignments | Role assignments on the cluster, keyed by an arbitrary static name. Use the roles of Azure RBAC for Kubernetes ("Azure Kubernetes Service RBAC Cluster Admin", "... Admin", "... Writer", "... Reader") and "Azure Kubernetes Service Cluster User Role" to fetch the kubeconfig. | <pre>map(object({<br/>    principal_id         = string<br/>    role_definition_name = string<br/>    principal_type       = optional(string)<br/>  }))</pre> | `{}` | no |
| run\_command\_enabled | Whether `az aks command invoke` may run commands in the cluster through the Azure API. It is a way in without a network path, controlled by Azure RBAC. | `bool` | `false` | no |
| service\_cidr | Address range of the Kubernetes services. It must not overlap with the virtual network, the pods or a connected network. | `string` | `"10.245.0.0/16"` | no |
| sku\_tier | Pricing tier of the control plane. "Free" has no cost and no SLA, "Standard" has an uptime SLA. | `string` | `"Free"` | no |
| subnet\_id | Resource ID of the subnet of the nodes. With Azure CNI Overlay only the nodes get an address from it. It must be large enough for the nodes and for the surge nodes of an upgrade. | `string` | n/a | yes |
| tags | Tags to assign to the cluster. | `map(string)` | `{}` | no |
| tenant\_id | ID of the Microsoft Entra tenant that authenticates the users of the cluster. | `string` | n/a | yes |

## Outputs

| Name | Description |
|------|-------------|
| cluster\_ca\_certificate | Base64 encoded certificate authority of the API server. |
| fqdn | Public DNS name of the API server. For a private cluster it resolves to the private IP address (if private\_cluster\_public\_fqdn\_enabled). |
| host | URL of the API server, for the host argument of the kubernetes and helm providers. With local accounts disabled, sign in with the Microsoft Entra ID of the caller (kubelogin or the azure CLI), not with a client certificate. |
| id | Resource ID of the cluster. |
| kubelet\_identity\_object\_id | Object ID of the kubelet identity, which pulls images. |
| name | Name of the cluster. |
| node\_resource\_group | Name of the resource group that holds the nodes, the load balancer and the disks. |
| oidc\_issuer\_url | Issuer URL of the cluster for federated credentials of workload identities. |
| private\_fqdn | Private DNS name of the API server of a private cluster, null for a public cluster. |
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
