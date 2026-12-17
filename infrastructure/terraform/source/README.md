# tf-az-proto-source

> **Taken down in December 2026** after the migration experiments of the thesis: the configuration was removed and everything it created destroyed, except the registrations of the resource providers (`teardown.tf` says why). The text below describes the environment as it was. To build it again, revert the commit that removed the configuration and apply, before PROTO TARGET (which peers with this network).

Terraform for the PROTO SOURCE subscription: a virtual network, a Tailscale subnet router VM and a Key Vault that holds the router's auth key.

```
Your Mac ── tailnet ── router VM (snet-router 10.10.0.0/24) ── VNet 10.10.0.0/16
                            │
                            └── reads the auth key from Key Vault with its managed identity
```

The VM advertises the whole VNet, so anything added to it later (AKS, PostgreSQL, ...) is reachable without further changes here, as long as it lives inside `vnet_address_space`.

## Prerequisites

1. **Management repo applied.** It creates the subscription, the resource group `rg-proto-source-gerwestce` and the storage account with the `tfstate` container that this repo's backend uses.
2. **Tailnet policy.** The policy file is managed in [`tf-tailscale`](https://github.com/seschiessl/tf-tailscale) (`policy.hujson`). It has to contain the tag, the auto approval of the route and, for `tailscale ssh`, an `ssh` rule for the tag (the default policy only allows SSH to your own devices, and a tagged node does not count as one):

   ```jsonc
   "tagOwners": {
     "tag:az-proto-source": ["autogroup:admin"]
   },
   "autoApprovers": {
     "routes": {
       "10.10.0.0/16": ["tag:az-proto-source"]
     }
   },
   "ssh": [
     {
       "action": "accept",
       "src":    ["autogroup:member"],
       "dst":    ["tag:az-proto-source"],
       "users":  ["azureuser"]
     }
   ]
   ```

   Without the `autoApprovers` entry the route has to be approved by hand under *Machines → router-proto-source → Edit route settings*.
3. **Tailscale credentials for runs from your workstation.** The pipeline signs in without a secret (see GitHub Actions below), a run from the command line uses a personal API access token instead: create one under *Settings → Keys → Generate access token* and export it. It acts as you, so it can hand out the tag, and it expires after at most 90 days, so no standing secret is left around:

   ```bash
   export TAILSCALE_API_KEY=tskey-api-...
   ```

4. **Azure login** as a user with Owner on the subscription (`az login`).

## GitHub Actions

The workflow (`.github/workflows/terraform.yml`) signs in to Tailscale without a secret, with a federated identity: the provider exchanges the OIDC token of the workflow for a short-lived access token. The identity (scope `auth_keys`, tag `tag:az-proto-source`, subject `repo:seschiessl@73319152/tf-az-proto-source@1450639550:*` in GitHub's immutable format) is managed in [`tf-tailscale`](https://github.com/seschiessl/tf-tailscale) (`identities.tf`). The repository variables `TAILSCALE_OAUTH_CLIENT_ID` and `TAILSCALE_AUDIENCE` hold its client ID and audience, they are not secrets.

## Apply

```bash
terraform init
terraform apply -var-file=config/this.tfvars
```

The VM enrols itself a few minutes after it has booted (cloud-init installs Tailscale, waits for the Key Vault role assignment to propagate, then runs `tailscale up`). Then, on your Mac:

```bash
tailscale up --accept-routes
tailscale status | grep router-proto-source
tailscale ssh azureuser@router-proto-source   # no inbound SSH is open
```

If it does not show up, look at `/var/log/cloud-init-output.log` on the VM (serial console in the portal works, boot diagnostics are enabled).

## Argo CD

GitOps for the cluster with the managed Argo CD of AKS (`argocd.tf`, the cluster extension `Microsoft.ArgoCD`). Azure installs, patches and runs it, and **its own configuration is the settings of the extension in this repository**, not the config maps in the cluster (direct edits of them are not supported), so Argo CD does not manage itself. It deploys what is in the repository [argocd-proto](/infrastructure/argocd): Envoy Gateway and what comes after it.

- **Footprint.** High availability (the default, it needs four nodes), Dex, the notifications and the ApplicationSet controller are switched off, and every component has small resource requests. What remains is the application controller, the repo server, the API server with the UI, and Redis.
- **Access.** The UI is at https://argocd.proto-source.seschiessl.de, through the internal Envoy Gateway and the tailnet (see "DNS and certificates"). Sign in with Microsoft Entra ID, the local `admin` account is switched off. Without the gateway, a port forward still works, the server speaks plain HTTP behind the gateway: `kubectl -n argocd port-forward svc/argocd-server 8080:80`, then open http://localhost:8080.
- **Single sign-on.** Microsoft Entra ID, with the workload identity of the cluster and no client secret: the app registration `Argo CD PROTO SOURCE` has a federated credential for the service account `argocd/argocd-server`, which signs in as the app with its own token. Members of the Entra group `Argo CD admins PROTO SOURCE` are admins, everybody else has no access, and the local `admin` account is switched off (`configs.cm.admin.enabled`). If the single sign-on is ever broken, set `argocd_sso` to `null` and apply, which brings the local account back with the password in the secret `argocd-initial-admin-secret`, or use `kubectl` directly, which does not depend on Argo CD. The Entra ID objects (app registration, enterprise application, federated credential, group) are managed by [tf-entra-id](https://github.com/seschiessl/tf-entra-id), the pipeline of this repository has no permissions in the directory. Its output `argocd_sso` has the three IDs of the variable `argocd_sso` here, which are identifiers and no secrets. The groups claim lists all security groups of the user, because groups cannot be assigned to an application in the free edition of Entra ID, that is fine for a tenant of this size. The settings are in `argocd.tf`; the redirect URI is `https://argocd.<dns_domain>/auth/callback`.
- **Reading the repository.** A read-only deploy key of `argocd-proto`. The private key exists only as a secret in the cluster, never in Terraform or in the state, see the README of the repository.
- **Bootstrap.** The `Application` objects are Kubernetes objects and have no Azure resource: one root `Application` in `argocd-proto/bootstrap` has to be applied once to a new cluster, it then creates all the others.

## DNS and certificates

The applications in the cluster are reachable under `*.proto-source.seschiessl.de` (`dns.tf`, the variable `dns_domain`). The names stay private:

- **Private zone.** A wildcard record points to a fixed address of the internal load balancer of Envoy Gateway (output `gateway_ip`, the same address is pinned in the EnvoyProxy of [argocd-proto](/infrastructure/argocd)). Only the virtual network reads the zone, and the tailnet through the split DNS of [tf-tailscale](https://github.com/seschiessl/tf-tailscale), which sends this domain to Azure's resolver at the router. Nothing is published in public DNS.
- **Public zone, for certificates only.** cert-manager issues a wildcard certificate from Let's Encrypt and has to prove control of the domain with a DNS-01 challenge, which needs a publicly resolvable zone. The domain is hosted elsewhere (Route 53), so one NS record delegates it to this zone: **set the four name servers of the output `dns_zone_name_servers` as an NS record for `proto-source.seschiessl.de` at the DNS host.** The zone holds nothing but the temporary challenge records.
- **Identity.** cert-manager writes those records as the user assigned identity `id-cert-manager-...` (role *DNS Zone Contributor* on the public zone only), through a federated credential for its service account `cert-manager/cert-manager`. There is no secret.

## PostgreSQL

A PostgreSQL flexible server for the applications of the cluster (`postgresql.tf`, built with the [PostgreSQL module](/infrastructure/terraform/modules/postgresql-flexible-server)): PostgreSQL 18, burstable `B1ms` (1 vCore, 2 GiB; **during the measured experiments a General Purpose `D2ds_v5`**, `postgresql_sku_name` in `config/this.tfvars`, because the B1ms is throttled to its baseline when its CPU credits are used up and the measurements would depend on the credits that are left; change it back afterwards, the change restarts the server), 128 GiB of storage without auto-grow (the 32 GiB tier has 120 IOPS, too slow to fill 10 GB for the experiments), about 17 EUR a month for the server plus the larger disk. It is in the delegated subnet `snet-postgresql` (10.10.2.0/28) and has **no public endpoint**. The server registers its name in the private zone `proto-source.postgres.database.azure.com`, which only the virtual network reads, and the tailnet through the split DNS of [tf-tailscale](https://github.com/seschiessl/tf-tailscale). **Microsoft Entra ID is the way to sign in; the one exception is the replication role** (below), because a replication connection does not take an Entra token, and for that the server also accepts passwords (`password_auth_enabled`, with a local administrator `psqladmin` whose generated password nobody uses). The administrators are the members of the group `PostgreSQL admins PROTO SOURCE` (managed in [tf-entra-id](https://github.com/seschiessl/tf-entra-id)) and the terraform identity of this subscription, which the pipeline of this repository uses to manage the **roles and grants** of the server with Terraform (`postgresql-roles.tf`: the roles of the applications are not created by hand). The database is `mailbox` (the mailbox application, `mailbox-identities.tf`); the extensions `citext` and `pg_trgm` that its schema uses are allowed (`azure.extensions`).

**Logical replication.** `wal_level` is `logical` (static: Azure restarts the server by itself when the parameter is applied, so apply it when no experiment runs). The number of slots and WAL senders (10 each) is enough. **The WAL that a slot holds back cannot be capped here**: `max_slot_wal_keep_size` is read-only on this service, so a slot that nobody reads would keep growing the WAL on the 128 GiB disk (requirement B1 of the thesis). The migration procedure therefore watches `pg_replication_slots` (`wal_status`, `safe_wal_size`) and drops a slot that is not read. The slots, publications and subscriptions themselves are part of the migration procedure, not of this repository.

**The migration roles.** Besides the roles of the applications there are two for the migration experiments. The Entra group `PostgreSQL migration PROTO SOURCE` (tf-entra-id, you are a member) has read-only access (`SELECT`) to the tables and sequences of the database `mailbox`, also to the ones that the mailbox service creates later (`postgresql-roles.tf`, variable `postgresql_migration_group`); `pg_dump` and the checks sign in as this group, with the name of the group as the user and the token of a member as the password. A **replication connection cannot do that**: the logical replication of the target server (iteration 1) and Debezium (iterations 2 and 3) use the replication protocol, which Azure does not let a Microsoft Entra token sign in to (a normal connection with the token works, one with `replication=database` is refused). That is why the native role `migration_repl` exists (`postgresql-replication.tf`): `REPLICATION`, a member of the migration group for the read access, nothing else. Its password is generated by Terraform and is in the Key Vault (`postgresql-replication-password`), nobody types it; the scripts of [tool-migration](/migration) read it from there. The local administrator's password is generated the same way (`postgresql-administrator-password`) and is not used. Both are in the state of this repository too, the storage account of the state has no anonymous access and no shared keys, so only identities with an Azure role on it can read the state.

**The administration service of the other environment** has a role here too (`administration_peer` in `postgresql-roles.tf`, the identity is the variable `peer_administration_identity`): the experiments run from one environment and read, fill and check the databases of both, so each server knows the identity of the administration service of PROTO TARGET with the same rights as its own. The servers are reached by address (the private zones of one network are not linked to the other), see argocd-proto.

**Backups cannot be switched off**, the shortest retention is 7 days (point-in-time restore); their storage is included in the price up to the size of the provisioned storage. The server is stopped and started with the power workflow of [tf-az-management](https://github.com/seschiessl/tf-az-management) (Azure starts a stopped server again by itself after 7 days).

Connect from your Mac through the tailnet. A member of the admin group signs in with **the name of the group as the user** and **their own token as the password** (not with their own user name):

```bash
export PGPASSWORD="$(az account get-access-token --resource-type oss-rdbms --query accessToken -o tsv)"
psql "host=$(terraform output -raw postgresql_fqdn) dbname=mailbox user='PostgreSQL admins PROTO SOURCE' sslmode=require"
```

The host name is the one of the server (`<name>.postgres.database.azure.com`): it points to a name in the private zone, which only the virtual network and the tailnet resolve, to `10.10.2.4`. (Tested: the login, TLS 1.3 and PostgreSQL 18.6.)

**The roles of the applications are Terraform** (`postgresql-roles.tf`, the `postgresql` provider), nobody creates them by hand. An application signs in with a token of its user assigned managed identity (workload identity), there is no password; for the server that is a role with the name of the identity, tied to it by a security label of the extension `pgaadauth` (`oid=<object ID of the identity>`), followed by the grants on its databases. That is what the function `pgaadauth_create_principal` does; here it is `postgresql_role` + `postgresql_security_label` + `postgresql_grant`. A new application is its identity (like `mailbox-identities.tf`, with the federated credential of its service account) and one entry in `local.postgresql_applications`; the plan shows the role, the label and the grants. What an application may do is in `postgresql-roles.tf`: connect, create tables in the `public` schema, read and write (more or tighter grants are more `postgresql_grant` resources, or `database_privileges` and `schema_privileges` in the entry). The administration service of the mailbox application is the example for tighter: it does not own the tables of the mailbox service, which creates them with Flyway when it starts, so it gets `postgresql_default_privileges` (read, write and `TRUNCATE` on the tables, `UPDATE` on the sequences) on whatever that role creates. The database itself is created in the module call of the server (`databases`); schemas and tables belong to the application. Removing an entry drops the role (its objects are reassigned to the administrator first).

The pipeline reaches the server like you do: the run **joins the tailnet** (`tailscale: true`, the policy of [tf-tailscale](https://github.com/seschiessl/tf-tailscale) lets the temporary `tag:ci` node reach tcp 5432 in the subnet of the server and nothing more there) and signs in with the **Azure CLI** (`azure_login: true`), because the `postgresql` provider asks `DefaultAzureCredential` for a token, which finds the CLI session. It signs in to the server as the terraform identity of this subscription, an Entra administrator (`postgresql_administrators`), not a superuser. **A plan of this repository therefore needs the server, the router and the tailnet to be up**: after a stop with the power workflow of [tf-az-management](https://github.com/seschiessl/tf-az-management) start them before a run, otherwise the plan fails with a connection error (only when there are roles in the state or to create; the provider connects lazily). From a workstation the provider uses your own `az login`, as a member of the admin group, who sign in with the name of the group: `terraform plan -var-file=config/this.tfvars -var 'postgresql_username=PostgreSQL admins PROTO SOURCE'`.

Application pods get a token for the resource `https://ossrdbms-aad.database.windows.net` with their federated credential and use it as the password; the mailbox and administration services do exactly that.

## Re-enrolling the router

The auth key is single-use. If the VM is replaced or removed from the tailnet, raise `enrollment_generation` of the `router` module in `router.tf` (for example from `"1"` to `"2"`) and merge it, the pipeline does the rest. From the command line, the same can be done with:

```bash
terraform apply -var-file=config/this.tfvars -replace=module.router.terraform_data.enrollment
```

This replaces the key, the secret and the VM together. Tailscale keeps the name `router-proto-source` for the old machine until it is deleted, so the new one would be called `router-proto-source-1`: delete the old machine in the Tailscale admin console before the new VM enrols (or rename the new one afterwards). Tailscale itself is installed in the version of `tailscale_version` of the module, from its signed apt repository.

## AKS

A small, private Kubernetes cluster for a prototype (`aks.tf`, built with the [kubernetes cluster module](/infrastructure/terraform/modules/kubernetes-cluster)). Not highly available: the Free tier and one or two burstable nodes that run the workloads too, scaled by the cluster autoscaler.

- **Private API server.** It lives behind a private endpoint in `snet-aks` (10.10.1.0/24), inside the range that the router advertises, so `kubectl` works through the tailnet and nowhere else. The router also advertises Azure's DNS resolver (`168.63.129.16/32`), and `tf-tailscale` sends queries for `privatelink.germanywestcentral.azmk8s.io` to it (split DNS), so the private name of the API server resolves on every device of the tailnet and a plain `az aks get-credentials` works. Make sure your Mac accepts the routes and the DNS settings of the tailnet (`tailscale up --accept-routes`, the DNS default is on). The cluster has no public DNS name (`private_cluster_public_fqdn_enabled = false`): the private name is the only one, so a client that is not on the tailnet cannot even resolve it. A run of GitHub Actions reaches the API server the same way, by joining the tailnet as `tag:ci` (the `tailscale` option of the shared deploy workflow), and the policy of the tailnet lets that node reach only HTTPS (tcp 443) in `10.10.0.0/16` and DNS (port 53) at `168.63.129.16`, not the devices of the owner and not SSH (`tf-tailscale`, `policy.hujson`).
- **Microsoft Entra ID only.** Local accounts are disabled and authorization is Azure RBAC for Kubernetes. `aks_cluster_admins` lists who gets `Azure Kubernetes Service RBAC Cluster Admin`: you, and the terraform identity of this subscription for the day Terraform manages resources inside the cluster.
- **Network.** Azure CNI Overlay with Cilium network policies. Pods use `10.244.0.0/16` and services `10.245.0.0/16`, which are not part of the virtual network and are never advertised to the tailnet. Keep them out of every network that the tailnet reaches. Pods are only reachable through services: expose an application with an internal load balancer, which gets an address in `snet-aks` and is therefore reachable through the tailnet and not from the internet.
- **Egress** goes through the Standard Load Balancer that AKS creates, with one public IP.
- **Size.** `aks_vm_size` is `Standard_B2ls_v2` (2 vCPU, 4 GB), with one node (`aks_min_node_count`) and a second one when pods do not fit (`aks_max_node_count`). The system pods of AKS reserve a good part of a node (about 1.1 of its 1.9 allocatable vCPUs on the first one, and 0.2 on each further one), so two small nodes leave about three times the CPU of one 8 GB node for the same price. The subscription is not allowed to deploy the older B-series or the Basv2 sizes in this region, and the Bsv2 quota (8 vCPUs) is shared with the router and the surge node of an upgrade: keep it above the router plus `aks_max_node_count` nodes plus one surge node. Check `az vm list-skus -l germanywestcentral --all true` for restrictions of type `Location` before choosing another size.
- **Cost** is about 70 a month with one node (the node, its disk, the load balancer with its egress IP and the private endpoint of the API server) and about 35 more while a second node runs. The budget of this subscription is 100, so a second node running all month pushes the forecast over it.

Connect:

```bash
az aks get-credentials --resource-group rg-proto-source-gerwestce --name aks-proto-source-gerwestce
kubelogin convert-kubeconfig -l azurecli
kubectl get nodes
```

A stopped cluster (`az aks stop`) cannot be changed by Terraform, start it before an apply. Upgrades of Kubernetes patch versions and of the node image run by themselves on Sundays at 02:00 UTC; moving to the next minor version is a change of `aks_kubernetes_version`.

## Notes

- **Network.** The VM has a public IP only for outbound traffic and direct WireGuard connections (UDP 41641). All other inbound traffic is denied.
- **Key Vault.** RBAC only, public endpoint. It is fine for a prototype; use a private endpoint or a firewall before putting anything sensitive in it.
- **DNS.** The private zones of this repository (the private cluster, the applications, PostgreSQL) resolve from your Mac because the router advertises Azure's resolver and `tf-tailscale` sends each zone to it (split DNS, one entry per zone): a new private zone needs one more entry there.
- **Provider registrations.** azurerm 5 does not register resource providers. `resource-providers.tf` registers the ones this repo needs.
