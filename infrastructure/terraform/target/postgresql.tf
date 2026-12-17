# A PostgreSQL flexible server for the applications of the cluster: the cheapest size, in a
# subnet of its own (VNet integration, no public endpoint), Microsoft Entra ID only (no
# password exists). Pods reach it through the virtual network, the tailnet through the
# router and the split DNS of tf-tailscale (dns.tf).
locals {
  # The server registers its name in this zone, so its host name is <name>.<zone>. A zone of its
  # own, so that the split DNS of the tailnet sends only these names to Azure's resolver.
  postgresql_dns_zone = "${var.tech_id}.postgres.database.azure.com"

  # Globally unique: the suffix is the start of the subscription ID.
  postgresql_name = "psql-${var.tech_id}-${substr(replace(var.subscription_id, "-", ""), 0, 8)}"

  # The host name of the server, known when the plan starts (the provider of the roles needs it
  # before the server exists in a new environment).
  postgresql_host = "${local.postgresql_name}.postgres.database.azure.com"
}

resource "azurerm_private_dns_zone" "postgresql" {
  name                = local.postgresql_dns_zone
  resource_group_name = data.azurerm_resource_group.this.name
  tags                = local.tags

  depends_on = [azurerm_resource_provider_registration.this]
}

resource "azurerm_private_dns_zone_virtual_network_link" "postgresql" {
  name                = "link-${module.virtual_network.name}"
  private_dns_zone_id = azurerm_private_dns_zone.postgresql.id
  virtual_network_id  = module.virtual_network.id
  tags                = local.tags

  registration_enabled = false
}

module "postgresql" {
  source = "../modules/postgresql-flexible-server"

  name                = local.postgresql_name
  resource_group_name = data.azurerm_resource_group.this.name
  location            = var.location
  tenant_id           = data.azurerm_client_config.current.tenant_id
  tags                = local.tags

  delegated_subnet_id = module.virtual_network.subnet_ids["snet-postgresql"]
  private_dns_zone_id = azurerm_private_dns_zone.postgresql.id

  # PostgreSQL 18, size from var.postgresql_sku_name, no auto-grow. The automated backups cannot be switched off, 7 days
  # of retention is the shortest.
  sku_name       = var.postgresql_sku_name
  administrators = var.postgresql_administrators

  # 128 GiB: the data of the experiments is up to 10 GB, plus indexes, plus the WAL that a replication
  # slot holds back on the source (requirement B1 of the thesis). The default of 32 GiB has a tier with
  # 120 IOPS, which would take hours to seed 10 GB; 128 GiB has 500 IOPS (the size can only grow).
  storage_mb = 131072

  # The databases of the applications. Their roles (for the workload identities of the pods) are
  # created inside the databases by Terraform, see postgresql-roles.tf.
  databases = {
    mailbox = {}
  }

  # Extensions have to be allowed before a database can create them. The schema of the mailbox service
  # uses citext (case insensitive names) and pg_trgm (search in subjects).
  #
  # The subscription of the logical replication (iteration 1 of the migration experiments) runs on this server: an
  # apply worker plus a worker for the copy of each table, which are taken from the pool of max_worker_processes. The
  # default of 8 is used up by the extensions of the service (availability, cron, statistics, query store) and the
  # replication launcher, so the copy workers never start and every table stays in the state "i" (found by the first
  # run). It is static: Azure restarts the server by itself when it is set.
  #
  # The server logs can be downloaded (az postgres flexible-server server-logs, 3 days): the warnings of the
  # replication workers ("out of background worker slots") are only there. Not a restart parameter.
  configurations = {
    "azure.extensions"         = "CITEXT,PG_TRGM"
    "max_worker_processes"     = "16"
    "logfiles.download_enable" = "on"
  }

  depends_on = [
    azurerm_resource_provider_registration.this,
    azurerm_private_dns_zone_virtual_network_link.postgresql,
  ]
}
