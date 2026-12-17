module "router" {
  source = "../modules/tailscale-router"

  name                = "router-${local.suffix}"
  hostname            = "router-${var.tech_id}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tags                = local.tags

  subnet_id     = module.virtual_network.subnet_ids["snet-router"]
  key_vault_id  = module.key_vault.id
  key_vault_uri = module.key_vault.vault_uri

  # The virtual network. Not Azure's DNS resolver (168.63.129.16): the router of PROTO SOURCE advertises
  # it already and the address is the same in every network, so the tailnet could ask only one of them.
  # This router answers DNS itself, on a fixed address (the first one that Azure hands out in the subnet),
  # and forwards to the resolver of its own network. The name servers of the domains of this
  # environment in tf-tailscale (dns.tf) are that address: 10.20.0.4.
  advertised_routes     = var.vnet_address_space
  tailscale_tags        = [var.tailscale_tag]
  private_ip_address    = cidrhost(var.router_subnet_address_prefix, 4)
  dns_forwarder_enabled = true

  # The routes are set on the first boot. A new VM needs a new single-use auth key,
  # which changing this value replaces together with the VM.
  enrollment_generation = "1"

  vm_size              = var.router_vm_size
  admin_username       = var.admin_username
  admin_ssh_public_key = var.admin_ssh_public_key

  # The module writes the auth key, which needs the role assignments of the vault.
  depends_on = [module.key_vault, azurerm_resource_provider_registration.this]
}
