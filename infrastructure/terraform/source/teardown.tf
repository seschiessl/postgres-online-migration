# PROTO SOURCE was taken down after the migration experiments of the thesis (December 2026). Everything that this
# repository created is destroyed by the apply that follows the removal of its configuration, except:
#   - the registrations of the resource providers (resource-providers.tf): free, and the subscription keeps the access
#     to PostgreSQL in this region that Microsoft granted on request
#   - the resource group and the storage account of the state, which belong to tf-az-management
# To build the environment again, revert the commit that removed the configuration.

# The roles, grants and labels inside the PostgreSQL server go with the server: Terraform only forgets them, so that the
# apply does not have to sign in to the server and drop them one by one (a role that owns objects can not be dropped).
# The plan still reads them, so the server and the router have to be running for it (power workflow of
# tf-az-management).
locals {
  postgresql_host = "psql-${var.tech_id}-${substr(replace(var.subscription_id, "-", ""), 0, 8)}.postgres.database.azure.com"
}

removed {
  from = postgresql_role.replication

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_role.application

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_security_label.application

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.database

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.schema_public

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.administration_tables

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.administration_sequences

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_role.migration

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_security_label.migration

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.migration_database

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.migration_schema

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.migration_tables

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.migration_sequences

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.migration_tables

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.migration_sequences

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.administration_peer_tables

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_grant.administration_peer_sequences

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.administration_peer_tables

  lifecycle {
    destroy = false
  }
}

removed {
  from = postgresql_default_privileges.administration_peer_sequences

  lifecycle {
    destroy = false
  }
}

# Argo CD goes with the cluster. Removing the extension on its own would wait for the agent in the cluster.
removed {
  from = azurerm_kubernetes_cluster_extension.argocd

  lifecycle {
    destroy = false
  }
}
