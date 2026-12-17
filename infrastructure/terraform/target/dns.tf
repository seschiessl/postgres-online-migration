# The names of the applications in the cluster: everything under var.dns_domain.
#
# Two zones carry the same name, on purpose:
#
#   - The private zone holds the real records, a wildcard that points to the internal load
#     balancer of Envoy Gateway. Only the virtual network can read it, and the tailnet through
#     the split DNS of tf-tailscale (dns.tf), so the address never appears in public DNS.
#   - The public zone is empty except for the temporary TXT records with which cert-manager
#     proves to Let's Encrypt that it controls the domain (the DNS-01 challenge, the only kind
#     that can issue a wildcard certificate). The domain itself is hosted elsewhere, so it is
#     delegated to this zone: add the name servers of the output dns_zone_name_servers as an NS
#     record for var.dns_domain there.
#
# Inside the virtual network the private zone wins, everywhere else the public one answers.

locals {
  # A fixed address for the internal load balancer of Envoy Gateway, near the end of the
  # subnet where the addresses of the nodes (handed out from the start) do not reach. It is
  # pinned in the EnvoyProxy of the repository argocd-proto, the wildcard record points to it.
  gateway_ip = cidrhost(var.aks_subnet_address_prefix, 250)
}

resource "azurerm_private_dns_zone" "apps" {
  name                = var.dns_domain
  resource_group_name = data.azurerm_resource_group.this.name
  tags                = local.tags

  depends_on = [azurerm_resource_provider_registration.this]
}

resource "azurerm_private_dns_zone_virtual_network_link" "apps" {
  name                = "link-${module.virtual_network.name}"
  private_dns_zone_id = azurerm_private_dns_zone.apps.id
  virtual_network_id  = module.virtual_network.id
  tags                = local.tags

  # The records are created by hand or by Terraform, a machine must not register itself.
  registration_enabled = false
}

resource "azurerm_private_dns_a_record" "wildcard" {
  name                = "*"
  private_dns_zone_id = azurerm_private_dns_zone.apps.id
  ttl                 = 300
  records             = [local.gateway_ip]
  tags                = local.tags
}

resource "azurerm_dns_zone" "acme" {
  name                = var.dns_domain
  resource_group_name = data.azurerm_resource_group.this.name
  tags                = local.tags

  depends_on = [azurerm_resource_provider_registration.this]
}

# cert-manager writes the challenge records with this identity. The token of its service
# account is exchanged for a token of the identity, there is no secret to store or rotate.
module "cert_manager_identity" {
  source = "../modules/user-assigned-identity"

  name                = "id-cert-manager-${local.suffix}-001"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  # Only the public zone, which holds nothing but challenge records.
  role_assignments = {
    dns = {
      scope                = azurerm_dns_zone.acme.id
      role_definition_name = "DNS Zone Contributor"
    }
  }

  federated_identity_credentials = {
    cert-manager = {
      issuer  = module.aks.oidc_issuer_url
      subject = "system:serviceaccount:cert-manager:cert-manager"
    }
  }
}
