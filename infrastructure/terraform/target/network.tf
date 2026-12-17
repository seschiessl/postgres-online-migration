module "virtual_network" {
  source = "../modules/virtual-network"

  name                = "vnet-${local.suffix}"
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  address_space       = var.vnet_address_space
  tags                = local.tags

  # Only Tailscale's WireGuard port is open, so peers can connect directly instead
  # of through a relay. Everything else inbound is denied by the default rules.
  network_security_groups = {
    "nsg-router-${local.suffix}" = {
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
    # Default outbound access is being retired, the router uses its public IP instead.
    snet-router = {
      address_prefixes       = [var.router_subnet_address_prefix]
      network_security_group = "nsg-router-${local.suffix}"
    }

    # The nodes of the AKS cluster and the private endpoint of its API server. The
    # route of the router covers it, so it is reachable through the tailnet.
    snet-aks = {
      address_prefixes = [var.aks_subnet_address_prefix]
    }

    # The PostgreSQL flexible server (VNet integration): the subnet is delegated to the service,
    # which puts the server's network interface in it. No public endpoint exists.
    snet-postgresql = {
      address_prefixes = [var.postgresql_subnet_address_prefix]
      delegation = {
        name         = "postgresql"
        service_name = "Microsoft.DBforPostgreSQL/flexibleServers"
        actions      = ["Microsoft.Network/virtualNetworks/subnets/join/action"]
      }
    }
  }

  depends_on = [azurerm_resource_provider_registration.this]
}
