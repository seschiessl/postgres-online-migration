subscription_id = "00000006-0000-4000-8000-000000000006"
tenant_id       = "00000012-0000-4000-8000-000000000012"
location        = "Germany West Central"
location_short  = "gerwestce"
tech_id         = "proto-target"

# Must stay unique across all networks reachable through the tailnet.
vnet_address_space           = ["10.20.0.0/16"]
router_subnet_address_prefix = "10.20.0.0/24"
aks_subnet_address_prefix    = "10.20.1.0/24"

# Delegated to the PostgreSQL flexible server, nothing else lives in it.
postgresql_subnet_address_prefix = "10.20.2.0/28"

# The applications in the cluster are reachable under this domain (dns.tf). The domain is
# hosted outside of Azure and delegated to the public zone created here.
dns_domain = "proto-target.seschiessl.de"

# Single sign-on of Argo CD, managed by tf-entra-id (output argocd_sso_proto_target).
argocd_sso = {
  client_id      = "00000015-0000-4000-8000-000000000015"
  tenant_id      = "00000012-0000-4000-8000-000000000012"
  admin_group_id = "00000007-0000-4000-8000-000000000007"
}

admin_ssh_public_key = "ssh-ed25519 AAAA... admin@example.org"

# Object IDs: the administrator and the terraform managed identity of this subscription.
key_vault_secrets_officers = {
  user      = "0000000e-0000-4000-8000-00000000000e"
  terraform = "00000013-0000-4000-8000-000000000013"
  # The terraform identity of the shared subscription (id-terraform-shared-gerwestce-001): tf-confluent signs in as
  # it and keeps the Kafka cluster's access (and reads the Cloud API key) in this Key Vault, next to the pods.
  terraform-shared = "0000000c-0000-4000-8000-00000000000c"
}

# Cluster admins of AKS: the administrator and the terraform managed identity of this
# subscription (the pipeline, for the resources that Terraform manages inside the cluster).
aks_cluster_admins = {
  user = {
    principal_id   = "0000000e-0000-4000-8000-00000000000e"
    principal_type = "User"
  }
  terraform = {
    principal_id   = "00000013-0000-4000-8000-000000000013"
    principal_type = "ServicePrincipal"
  }
}

# The Entra administrator that the postgresql provider signs in as in the pipeline: the terraform identity
# of this subscription, which is one of postgresql_administrators.
postgresql_username = "id-terraform-proto-target-gerwestce-001"

# The group that administers the PostgreSQL server (tf-entra-id, output postgresql_admins_proto_target).
postgresql_administrators = {
  admins = {
    object_id      = "0000000f-0000-4000-8000-00000000000f"
    principal_name = "PostgreSQL admins PROTO TARGET"
    principal_type = "Group"
  }
  # The pipeline of this repository signs in as the terraform identity of this subscription
  # (the same one that is Owner here) and manages the roles and grants of the server with it.
  terraform = {
    object_id      = "00000013-0000-4000-8000-000000000013"
    principal_name = "id-terraform-proto-target-gerwestce-001"
    principal_type = "ServicePrincipal"
  }
}

# The container registry of the shared subscription (tf-az-shared).
aks_container_registry_ids = {
  shared = "/subscriptions/0000000b-0000-4000-8000-00000000000b/resourceGroups/rg-shared-gerwestce/providers/Microsoft.ContainerRegistry/registries/crshared0000000b"
}

# PROTO SOURCE: the other side of the peering (peering.tf).
peer = {
  subscription_id      = "00000002-0000-4000-8000-000000000002"
  resource_group_name  = "rg-proto-source-gerwestce"
  virtual_network_name = "vnet-proto-source-gerwestce"
}

# The identity of the administration service of PROTO SOURCE (its principal ID is the object ID in the tenant).
peer_administration_identity = {
  name         = "id-administration-proto-source-gerwestce-001"
  principal_id = "0000000a-0000-4000-8000-00000000000a"
}

# The Entra group that signs in for the migration experiments (tf-entra-id, output postgresql_migration_proto_target).
postgresql_migration_group = {
  object_id = "00000005-0000-4000-8000-000000000005"
  name      = "PostgreSQL migration PROTO TARGET"
}

# The migration experiments (10 GB seed, copy, replication) use up the CPU credits of the burstable B1ms and are then
# throttled to the baseline, which makes the measurements depend on the credits that are left. For the measured runs
# the server is a General Purpose D2ds_v5 (2 vCores, 8 GiB, about 0.23 USD per hour). After the experiments set this
# back to B_Standard_B1ms (or remove the line): the change restarts the server.
postgresql_sku_name = "GP_Standard_D2ds_v5"
