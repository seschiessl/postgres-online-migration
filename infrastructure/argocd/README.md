# argocd-proto

What the managed Argo CD of the two AKS clusters deploys: **PROTO SOURCE** and **PROTO TARGET**, the two environments of the thesis prototype. Argo CD itself is the managed cluster extension of AKS and is configured in [`tf-az-proto-source`](/infrastructure/terraform/source) and [`tf-az-proto-target`](/infrastructure/terraform/target) (`argocd.tf`), not here: Azure owns its config maps, so Argo CD does not manage itself.

```
base/                       what is deployed, the same in every environment
  apps/                     the Applications (the registries of the charts, Envoy Gateway, cert-manager, the configuration of both, the routes, the applications)
  envoy-gateway-config/     GatewayClass, EnvoyProxy, the wildcard Certificate and the Gateway
  cert-manager-config/      the ClusterIssuer
  routes/                   the HTTPRoute of Argo CD
  service-mailbox/, service-administration/, app-mailbox/, app-administration/   the two services and the two web pages of the mailbox application (named like their repositories)
  environment/              the Kustomize component that puts the values of an environment into all of the above
clusters/
  proto-source/ and proto-target/            one directory per environment, with the same shape:
    bootstrap/root-app.yaml  the root Application of the cluster (app of apps), applied by hand once
    environment/             the values of the environment: ONE file, environment.yaml (what is different between the two)
    apps/                    base/apps with the paths of this cluster
    service-mailbox/, service-administration/, ...   base/<name> with the values of the environment (what an Application deploys)
bootstrap/connect-repository.sh   lets the Argo CD of a cluster read this repository (the deploy key), for either cluster
```

A change is a commit to `main`: Argo CD syncs automatically, prunes what was removed, and puts back what was changed by hand in the cluster. Anyone who can push to `main` deploys to the cluster, and branch protection is not available for private repositories on this GitHub plan, so use pull requests by habit.

## Setting up a new cluster

1. The extension is installed by the Terraform of the environment (`tf-az-proto-source`, `tf-az-proto-target`). Check `kubectl -n argocd get pods`.
2. `bootstrap/connect-repository.sh` creates the SSH key pair, puts the private key into a secret in the cluster and prints the public key. Add that key as the read-only deploy key of this repository (`tf-github`, `deploy_keys` of `argocd-proto`). The private key is never stored anywhere else.
3. `kubectl apply -f clusters/<environment>/bootstrap/root-app.yaml` (with the context of that cluster: `aks-proto-source-gerwestce` or `aks-proto-target-gerwestce`; the file of the other environment would deploy its values into the wrong cluster). From then on everything is created from `clusters/<environment>/apps/`.

Waves order it: the registries of the charts (-1), the controllers of Envoy Gateway and cert-manager (0), their configuration (1), the routes (2), the applications (3). Inside `base/envoy-gateway-config`, the Gateway (2) waits for the Certificate (1).

## The migration router

`clusters/proto-source/migration-router/` (only in PROTO SOURCE) is the **stable address of the migration experiments**: nginx that forwards `/api/` to the mailbox service of the active environment. The load generator and the clients call `http://migration-router.migration-router.svc/api/v1`, and the switch-over of a migration is to change which environment is active, without a change for the caller:

| State | Forwards to |
| --- | --- |
| `source` (the pod starts in it) | `service-mailbox.service-mailbox.svc` of this cluster, http |
| `target` | the gateway of PROTO TARGET `10.20.1.250:443` over the peering, https, with the host name and the (checked) certificate of `mailbox.proto-target.seschiessl.de` |

```bash
kubectl --context aks-proto-source-gerwestce -n migration-router exec deploy/migration-router -- cat /tmp/active.conf   # which one
kubectl --context aks-proto-source-gerwestce -n migration-router exec deploy/migration-router -- sh -c 'cp /config/active-target.conf /tmp/active.conf && nginx -s reload'   # switch to the target
kubectl --context aks-proto-source-gerwestce -n migration-router exec deploy/migration-router -- sh -c 'cp /config/active-source.conf /tmp/active.conf && nginx -s reload'   # and back
```

A reload takes a second, requests under way finish on the old workers. `GET /router/active` answers `source` or `target`, every answer carries `X-Router-Backend`, and the answers of the service carry `X-Database` as before, which is how `anfragen.csv` shows the switch (`quelle` → `ziel`). The state lives in the pod: a restart is a switch back to `source`. The write freeze of the source is set on the service itself (`PUT /api/v1/ops/write-freeze`, through its own host name, not through the router).

**The namespace `migration-jobs`** (`clusters/proto-target/migration-jobs/`, only in PROTO TARGET) is where [tool-migration](/migration) runs the data path of iteration 0 (`pg_dump | pg_restore` as a Job between the two servers), so that 10 GB do not pass through the machine of the person who runs the experiment. It holds nothing permanent: the script creates a Job and a Secret with short-lived tokens and deletes the Secret afterwards.

**Kafka Connect** (`clusters/proto-target/kafka-connect/`, only in PROTO TARGET) is the worker of iterations 2 and 3 of the migration experiments: Debezium reads the PostgreSQL server of PROTO SOURCE (a replication connection as the role `migration_repl`) and writes to topics in Confluent Cloud (a Basic cluster, [tf-confluent](https://github.com/seschiessl/tf-confluent)); the Debezium JDBC sink (iteration 2) writes to the server of this environment with the workload identity of the pod (`kafka-connect`, no password). The image is built in [tool-migration](/migration) (`connect/`, pushed to the registry as `connect:main`, Renovate pins the digest). It is **off (0 replicas)**: the cluster has little memory to spare, the scripts of an experiment scale it to 1 and back, and Argo CD ignores that (`ignoreDifferences`). Its REST interface is not exposed (no ingress): the scripts use `kubectl exec` or `port-forward`.

The secrets come from the Key Vaults with the **Secrets Store CSI driver** (the AKS add-on, enabled in tf-az-proto-target) and the workload identity of the pod: the Kafka API key of the account `sa-connect` ([tf-confluent](https://github.com/seschiessl/tf-confluent)) in the Key Vault of this environment, and the password of the role `migration_repl` in the Key Vault of PROTO SOURCE (a file, read by the connector configuration with `${directory:/secrets/source:source-password}`, so that it is not stored in plain text in the configuration topic). Nothing secret is in git, in a script or in the state of Terraform.

## The environments

Both clusters run the same applications, built from the same `base/`; they differ only in **`clusters/<environment>/environment/environment.yaml`**: the database server and its role (`source` or `target`), the identities and their client IDs, the host names under `<environment>.seschiessl.de`, the address of the gateway, the certificate and the issuer. `base/` holds placeholders for these values (`environment`, `*.invalid`, `192.0.2.1`, the zero GUID), the component `base/environment` replaces them, and `kubectl kustomize clusters/<environment>/<directory>` shows the result. To see the whole difference between the environments: `diff clusters/proto-source/environment/environment.yaml clusters/proto-target/environment/environment.yaml`.

- **A new value that differs** is added in three places: the placeholder in `base/`, a rule in `base/environment/kustomization.yaml`, a key in both `environment.yaml` files.
- **A new manifest** in a directory of `base/` has to be added to its `kustomization.yaml`; the check `kustomize.yml` fails otherwise (the overlays would not have it) and builds every overlay.
- **A new application** is a directory in `base/`, its Application in `base/apps/` (with `path: clusters/environment/<name>`, the component replaces `environment`), and one `kustomization.yaml` in each `clusters/<environment>/<name>/` (copy one).
- **Images** are pinned by digest in `base/`, so one pull request of Renovate (a new digest) moves both clusters. What exists in one environment only goes into that environment's directory (plain manifests in `clusters/<environment>/<name>/`, its Application in `clusters/<environment>/apps/`).
- **The administration service has both databases** (`source` and `target`) in both clusters, by their fixed addresses `10.10.2.4` and `10.20.2.4` (the private DNS zone of one network is not linked to the other, so the names of the other server do not resolve), signed in with the managed identity of the administration service of its own cluster, which has a role in both servers (`administration_peer` in the Terraform of the two environments). That is what the verification of a load run (the writes are in the target) and the consistency check between source and target need; the experiments run from the administration service of PROTO SOURCE. Only the user name differs between the clusters (`administrationIdentityName`).

## Looking at it

https://argocd.proto-source.seschiessl.de, through the tailnet (user `admin`, the password below). Without the gateway, a port forward works too, the server speaks plain HTTP behind the gateway:

```bash
kubectl -n argocd port-forward svc/argocd-server 8080:80   # http://localhost:8080
kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d
```

## Gateway, names and certificate

Its Gateway API CRDs come with the Envoy Gateway chart. `GatewayClass/envoy-internal` puts the proxies of its Gateways behind an **internal** Azure load balancer. The one `Gateway/internal` has a fixed address in `snet-aks` (10.10.1.250, the output `gateway_ip` of `tf-az-proto-source`), which the wildcard record of the private DNS zone `proto-source.seschiessl.de` points to. The tailnet resolves the domain through Azure's resolver at the router (split DNS, `tf-tailscale`), nothing is in public DNS.

The Gateway terminates HTTPS with one wildcard certificate from Let's Encrypt that cert-manager issues and renews: DNS-01 challenge in the public zone of the domain (delegated to Azure by an NS record), with the workload identity of cert-manager and no secret. To publish an application, add an `HTTPRoute` for `<name>.proto-source.seschiessl.de` to `base/routes/` (the host name is a value of the environment, see "The environments") that refers to `Gateway/internal` in `envoy-gateway-system`. No DNS or certificate change is needed.

The ClusterIssuer has no account email (optional), so Let's Encrypt cannot send expiry mails. Check `kubectl get certificate -A` if a certificate looks old; cert-manager renews it 30 days before it expires.

## The mailbox application

`base/service-mailbox/` deploys [service-mailbox](/sample-app/service-mailbox), the application whose PostgreSQL database is migrated in the thesis, and `base/service-administration/` deploys [service-administration](/sample-app/service-administration), which seeds, resets, loads and checks it. Both have their own namespace with the `restricted` pod security level, a service account that carries the client ID of the managed identity (`id-mailbox-…`, `id-administration-…`, `mailbox-identities.tf` in [tf-az-proto-source](/infrastructure/terraform/source)), no password to the database (JDBC with the token plugin), and a route on `https://mailbox.proto-source.seschiessl.de` and `https://administration.proto-source.seschiessl.de` over the tailnet. `MAILBOX_DATABASE_ROLE=source` makes the answers of the service carry `X-Database: source`.

- **The mailbox service creates its schema** (Flyway) when it starts, as the owner of the tables. The administration service has only default privileges on them (tf-az-proto-source), so it works once the first one has started.
- **The administration service calls the mailbox service inside the cluster**: `baseUrl` of a load run is `http://service-mailbox.service-mailbox.svc/api/v1`. The network policy of `service-mailbox` lets the gateway and the namespace `service-administration` in.
- **The run files** (the CSV of every request) are on a 2 Gi volume of the administration service, they survive a restart of the pod. Fetch them through its API after a run.
- **The web page** `base/app-mailbox/` ([app-mailbox](/sample-app/app-mailbox)) is nginx with the built page, on `https://mail.proto-source.seschiessl.de`. It has no identity and no secret: nginx forwards `/api/` to `service-mailbox.service-mailbox.svc`, so the browser talks to one origin (no CORS) and the page shows the `X-Database` of the answers and the pause of the writes. The network policy of `service-mailbox` lets the namespace `app-mailbox` in.
- **The web page of the administration** `base/app-administration/` ([app-administration](/sample-app/app-administration)) is the same kind of nginx page, on `https://admin.<environment>.seschiessl.de`: seed, reset, load runs and consistency checks of the administration service of the same cluster (`service-administration.service-administration.svc`, whose network policy lets the namespace `app-administration` in). It has no identity and no secret.
- PROTO TARGET runs the same (from `base/`) with `MAILBOX_DATABASE_ROLE=target`, see "The environments".

## Updates with Renovate

A merge to `main` of an application repository builds and pushes its image (for example `mailbox:<commit>` and `mailbox:main`, [service-mailbox](/sample-app/service-mailbox)). **Renovate** turns that, and new versions of what is deployed, into pull requests, with you as the gate: you merge, Argo CD deploys. It is self-hosted, run by the workflow `.github/workflows/renovate.yml` (every three hours, and on demand with `gh workflow run renovate.yml`), there is no GitHub App. What it watches is `renovate.json5`:

- **Our own images:** the manifest says `mailbox:main@sha256:…`; when the tag `main` points to a new digest, Renovate proposes the new digest.
- **The Helm charts of the Applications** in `base/apps/` (cert-manager, Envoy Gateway): new chart versions.
- **The actions of the workflows**, pinned to a commit with the version as a comment.

The registry accepts Microsoft Entra tokens only. The run signs in with OIDC as an identity that can only **pull** from it and whose credential is valid for the branch `main` of this repository ([tf-az-shared](/infrastructure/terraform/shared), `ci-identities.tf`), and hands a short-lived registry token to Renovate as a host rule. Nothing here has a secret. The pull requests are opened with the token of the workflow, the repository setting that allows it is managed in tf-github (`actions_can_create_pull_requests`), the token is read-only otherwise. Nothing is merged without you; closing a pull request skips that update. One issue, the **Dependency Dashboard**, lists the pending updates and anything Renovate could not look up (the issues of this repository are enabled for it, in tf-github).

A pull request that changes `renovate.json5` or the workflow runs Renovate as a **dry run** with the configuration of the pull request (no registry credentials there, so our own image is not looked up): the log shows what it found and what it would do, and nothing is created. A new application is one more manifest directory in `kubernetes.managerFilePatterns` (and one entry in `ci_image_pushers` of tf-az-shared for its build).
