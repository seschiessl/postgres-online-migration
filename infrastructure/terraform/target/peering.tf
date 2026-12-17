# Peering with the virtual network of PROTO SOURCE (tf-az-proto-source). The two PostgreSQL servers have to reach each
# other for the logical replication of the migration experiments, over private addresses: the server of PROTO TARGET
# connects to the one of PROTO SOURCE (10.10.2.4) as a subscriber.
#
# Both directions are created here. The one in the other subscription is made with the same terraform identity, which
# has Network Contributor on that virtual network for it (tf-az-proto-source, peering.tf), and nothing else there.
#
# Only the traffic of the two networks, no forwarding: the routers keep advertising their own network to the tailnet
# and do not become a way between the networks. The private DNS zones of one network are not linked to the other, so
# the names of the other environment are not known here: use the address of the server in the connection string.
provider "azurerm" {
  alias = "peer"
  features {}
  subscription_id     = var.peer.subscription_id
  storage_use_azuread = true
}

locals {
  peer_virtual_network_id = "/subscriptions/${var.peer.subscription_id}/resourceGroups/${var.peer.resource_group_name}/providers/Microsoft.Network/virtualNetworks/${var.peer.virtual_network_name}"
}

resource "azurerm_virtual_network_peering" "to_peer" {
  name                      = "peer-to-${var.peer.virtual_network_name}"
  resource_group_name       = data.azurerm_resource_group.this.name
  virtual_network_name      = module.virtual_network.name
  remote_virtual_network_id = local.peer_virtual_network_id

  allow_virtual_network_access = true
  allow_forwarded_traffic      = false
  allow_gateway_transit        = false
  use_remote_gateways          = false
}

resource "azurerm_virtual_network_peering" "from_peer" {
  provider = azurerm.peer

  name                      = "peer-to-${module.virtual_network.name}"
  resource_group_name       = var.peer.resource_group_name
  virtual_network_name      = var.peer.virtual_network_name
  remote_virtual_network_id = module.virtual_network.id

  allow_virtual_network_access = true
  allow_forwarded_traffic      = false
  allow_gateway_transit        = false
  use_remote_gateways          = false
}
