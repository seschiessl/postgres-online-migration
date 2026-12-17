# tf-az-proto-target

Terraform for the PROTO TARGET subscription: the second environment of the thesis prototype, **the one a database is migrated to**. It is built like [tf-az-proto-source](/infrastructure/terraform/source) (read its README for the design: virtual network, Tailscale subnet router, Key Vault, private AKS cluster with the managed Argo CD, Envoy Gateway, DNS and certificates, PostgreSQL flexible server with the roles of the applications in Terraform). This README only describes what is different.

| | PROTO SOURCE | PROTO TARGET |
| --- | --- | --- |
| Virtual network | `10.10.0.0/16` | `10.20.0.0/16` (router `.0.0/24`, AKS `.1.0/24`, PostgreSQL `.2.0/28`) |
| Tailscale tag, router | `tag:az-proto-source`, `router-proto-source` | `tag:az-proto-target`, `router-proto-target` |
| Applications | `*.proto-source.seschiessl.de` | `*.proto-target.seschiessl.de` |
| PostgreSQL | `psql-proto-source-00000002`, database `mailbox` | `psql-proto-target-00000006`, database `mailbox` |
| Gateway address | `10.10.1.250` | `10.20.1.250` |

## Differences that matter

- **DNS.** Azure's resolver (`168.63.129.16`) is the same address in every virtual network and answers only from the private zones of the network that the query comes from. PROTO SOURCE advertises it to the tailnet, so a second router cannot: the tailnet would ask only one of them. This router therefore runs **a DNS forwarder on a fixed address, `10.20.0.4`** (`dns_forwarder_enabled`, `private_ip_address` of the router module), which asks the resolver of its own network. The name servers of the domains of this environment in [tf-tailscale](https://github.com/seschiessl/tf-tailscale) (`dns.tf`) are that address, reached through the route `10.20.0.0/16`. It serves `proto-target.seschiessl.de`, `proto-target.postgres.database.azure.com` and `proto-target.privatelink.germanywestcentral.azmk8s.io`.
- **The API server.** Its private DNS zone is a zone of our own, `proto-target.privatelink.germanywestcentral.azmk8s.io` (`aks.tf`), not the generated one of AKS (a new GUID per cluster). A fixed domain is what lets the tailnet tell the clusters apart (the generic `privatelink` entry of PROTO SOURCE stays). The identity of the cluster is *Private DNS Zone Contributor* on it.
- **Single sign-on of Argo CD** is on (its own app registration `Argo CD PROTO TARGET` and group `Argo CD admins PROTO TARGET` in tf-entra-id, `argocd_sso` here). It started off, because the app registration needs the OIDC issuer of the cluster, which exists only after the cluster.
- **Peering with PROTO SOURCE** (`peering.tf`): both directions, created here with the terraform identity of this subscription, which has *Network Contributor* on the virtual network of PROTO SOURCE for it (tf-az-proto-source, `peering_principals`). The logical replication of the migration needs the two PostgreSQL servers to reach each other over private addresses. The private zones are not linked across, so use the address of the other server (`10.10.2.4`) in a connection string, not its name. No forwarding: the routers keep advertising only their own network.
- **Providers.** `Microsoft.Compute` is still registered by [tf-az-management](https://github.com/seschiessl/tf-az-management); this repository registers the others.
- **DNS delegation.** The public zone `proto-target.seschiessl.de` exists for the certificates only: **set the four name servers of the output `dns_zone_name_servers` as an NS record for `proto-target.seschiessl.de`** at the DNS host (like for PROTO SOURCE), otherwise cert-manager cannot issue the wildcard certificate.
- **The administration service of the other environment** has a role in this server too (`administration_peer` in `postgresql-roles.tf`, the identity is the variable `peer_administration_identity`): the experiments run from one environment and read, fill and check the databases of both, so each server knows the identity of the administration service of PROTO SOURCE with the same rights as its own. The servers are reached by address, because the private zones of one network are not linked to the other (see argocd-proto).

## What the environment is for

The mailbox application runs here too (`service-mailbox/`, `service-administration/`, `app-mailbox/` and `app-administration/` in [argocd-proto](/infrastructure/argocd), with `MAILBOX_DATABASE_ROLE=target`), against the server in this subscription. A migration moves the data of the `mailbox` database from PROTO SOURCE to here and switches the application over; the answers of the services carry `X-Database: source` or `target`, which is what the measurements and the web page show.

The role **`PostgreSQL migration PROTO TARGET`** (the Entra group of the same name in tf-entra-id, `postgresql-roles.tf`) is what the migration experiments sign in with in this server ([tool-migration](/migration)): it reads and writes the data of the `mailbox` database (the restore of iteration 0 runs as this role), but cannot change the schema.

## Prerequisites and order

1. [tf-tailscale](https://github.com/seschiessl/tf-tailscale) applied (tag, route, identities, split DNS) and the four repository variables of this repository set (`TAILSCALE_OAUTH_CLIENT_ID`, `TAILSCALE_AUDIENCE`, `TAILSCALE_CI_CLIENT_ID`, `TAILSCALE_CI_AUDIENCE`, from its outputs).
2. [tf-entra-id](https://github.com/seschiessl/tf-entra-id) applied (group `PostgreSQL admins PROTO TARGET`): its object ID is in `config/this.tfvars`.
3. Quota for the Bsv2 family in this subscription: the router (2 vCPU), up to two nodes and one surge node of an upgrade (2 vCPU each) are 8 vCPUs.
4. Apply, set the NS record, then deploy with argocd-proto.

The rest (connection, roles, the router, a stopped environment) works as in the README of tf-az-proto-source: a stopped server or router makes a plan fail until the environment is started with the power workflow of tf-az-management.
