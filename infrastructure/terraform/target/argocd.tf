# Argo CD as the managed cluster extension of AKS (Microsoft.ArgoCD): Azure installs,
# patches and runs it, and its configuration is these settings, not the config maps in the
# cluster (direct edits of them are not supported). Argo CD then deploys what is in the
# repository argocd-proto: Envoy Gateway and what comes after it.
#
# The extension installs the community Helm chart of Argo CD, so the settings are its values.
# High availability is the default and needs four nodes, a prototype with one or two nodes
# switches it off. The components that nothing here uses are switched off as well: Dex (the
# single sign-on goes through Microsoft Entra ID, which Argo CD speaks natively), the notifications
# and the ApplicationSet controller (the applications of the repository are plain
# Applications, an app of apps).
#
# The UI is reachable at https://argocd.<dns_domain> through the internal Envoy Gateway (the
# HTTPRoute is in the repository argocd-proto): through the tailnet, not from the internet.
# The gateway terminates TLS, so the server itself speaks plain HTTP. `kubectl port-forward`
# and `argocd --port-forward` keep working as a way in that does not need the gateway.
# Single sign-on with Microsoft Entra ID, without a client secret. The app registration is
# the workload identity: the service account argocd-server has a federated credential on it
# (tf-entra-id, argocd-sso.tf) and signs in as the app with the token of the cluster. Members
# of the admin group get the role admin, everybody else gets no access (the default policy of
# the chart is empty). Groups of the token are matched by their object ID.
locals {
  argocd_sso_settings = var.argocd_sso == null ? {} : {
    "azure.workloadIdentity.enabled"          = "true"
    "azure.workloadIdentity.clientId"         = var.argocd_sso.client_id
    "azure.workloadIdentity.entraSSOClientId" = var.argocd_sso.client_id

    "configs.cm.oidc\\.config" = yamlencode({
      name     = "Microsoft Entra ID"
      issuer   = "https://login.microsoftonline.com/${var.argocd_sso.tenant_id}/v2.0"
      clientID = var.argocd_sso.client_id
      azure    = { useWorkloadIdentity = true }
      requestedIDTokenClaims = {
        groups = { essential = true }
      }
      requestedScopes = ["openid", "profile", "email"]
    })

    "configs.rbac.policy\\.csv" = "g, ${var.argocd_sso.admin_group_id}, role:admin"

    # The local admin account is off: everybody signs in with Microsoft Entra ID, a password
    # that is only in a secret of the cluster is not a second way in.
    "configs.cm.admin\\.enabled" = "false"
  }
}

resource "azurerm_kubernetes_cluster_extension" "argocd" {
  name           = "argocd"
  cluster_id     = module.aks.id
  extension_type = "Microsoft.ArgoCD"

  configuration_settings = merge(local.argocd_sso_settings, {
    "redis-ha.enabled"       = "false"
    "dex.enabled"            = "false"
    "notifications.enabled"  = "false"
    "applicationSet.enabled" = "false"
    # applicationSet.enabled is not honored by the chart of the extension (the controller
    # kept running), the replica count is. Nothing here uses ApplicationSets.
    "applicationSet.replicas" = "0"
    "global.logging.level"    = "warn"

    # TLS ends at the gateway (the certificate is a wildcard from Let's Encrypt, issued by
    # cert-manager). The url is what Argo CD puts into links and into the single sign-on
    # redirect. The backslash is part of the key: the chart's value is "server.insecure".
    "configs.params.server\\.insecure" = "true"
    "configs.cm.url"                   = "https://argocd.${var.dns_domain}"

    # Small requests, so that the scheduler and the autoscaler know what it needs. The
    # chart sets none, which lets it run on a node that has no room for it.
    "controller.resources.requests.cpu"    = "100m"
    "controller.resources.requests.memory" = "256Mi"
    "repoServer.resources.requests.cpu"    = "50m"
    "repoServer.resources.requests.memory" = "128Mi"
    "server.resources.requests.cpu"        = "25m"
    "server.resources.requests.memory"     = "64Mi"
    "redis.resources.requests.cpu"         = "25m"
    "redis.resources.requests.memory"      = "32Mi"
  })

  depends_on = [azurerm_resource_provider_registration.this]
}
