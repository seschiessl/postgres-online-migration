# tf-az-shared

Terraform for the SHARED subscription: what the clusters of PROTO SOURCE and PROTO TARGET have in common. Today that is the container registry.

```
AKS in PROTO SOURCE ──┐
                      ├── pull images (AcrPull of the kubelet identity) ──> container registry (this subscription)
AKS in PROTO TARGET ──┘
```

## Why a subscription of its own

The name of a registry is global (`<name>.azurecr.io`) and a registry cannot be moved, so renaming or moving it later means pushing every image again and changing every image reference. Subscriptions cost nothing, and the management subscription should stay small and not hold images.

## Container registry

An Azure Container Registry in the Basic tier (about 5 a month), built with the [container registry module](/infrastructure/terraform/modules/container-registry): the admin user and anonymous pull are disabled, so every request needs a Microsoft Entra token and a role. The Basic tier cannot be made private (that needs Premium, about ten times the price), the endpoint is reachable from the internet but not readable without a token.

**Pushing** needs `AcrPush`, grant it to the pipeline of an application.

**Pulling** needs `AcrPull` for the kubelet identity of each cluster. The [kubernetes cluster module](/infrastructure/terraform/modules/kubernetes-cluster) assigns it from the pipeline of the cluster when it gets the ID of the registry in `container_registry_ids`. Those pipelines run in other subscriptions and are not owners here, so `acr_pull_assigners` gives the terraform identity of each subscription the role *Role Based Access Control Administrator* on the registry **with a condition**: it can create and delete role assignments of the role `AcrPull` there, and of no other role. To let another subscription pull, add its terraform identity to `config/this.tfvars` and pass `container_registry_ids = { shared = <container_registry_id output> }` to its cluster.

## Workflows that push and read images

Two kinds of identities for GitHub Actions workflows (`ci-identities.tf`, the variables `ci_image_pushers` and `ci_image_readers`), signing in with OIDC and no secret, each with a credential for the branch `main` of one repository only (GitHub's immutable subject with the numeric IDs of owner and repository):

- **Pusher** (`id-ci-push-<repository>-…`, role *AcrPush* on the registry): the build of an application pushes its image. Today `app-mailbox`, `app-administration`, `service-mailbox` and `service-administration`.
- **Reader** (`id-ci-read-<repository>-…`, role *AcrPull*): the workflow of the GitOps repository that proposes new image digests reads which digest a tag points to. Today `argocd-proto`.

The values of the repository variables `AZURE_CLIENT_ID`, `AZURE_TENANT_ID` and `AZURE_SUBSCRIPTION_ID` of such a workflow are the output `ci_image_github_variables` (identifiers, not secrets). A new application is one more entry in `ci_image_pushers`.

## GitHub Actions

The workflow is the shared [terraform-deploy](https://github.com/seschiessl/gh-workflows) workflow: a plan on pull requests, and on a merge to `main` a plan, an approval in an issue and the apply of exactly that plan. It signs in to Azure with OIDC as the terraform identity of this subscription, created by `tf-az-management` (the variables `AZURE_CLIENT_ID`, `AZURE_TENANT_ID` and `AZURE_SUBSCRIPTION_ID` come from its `github_actions_variables` output) and reads the modules with the secret `MODULES_GITHUB_TOKEN`.

## Apply

```bash
terraform init
terraform apply -var-file=config/this.tfvars
```
