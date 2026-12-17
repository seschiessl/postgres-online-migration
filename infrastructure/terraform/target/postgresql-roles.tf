# The roles of the applications inside the PostgreSQL server, managed by Terraform with the postgresql
# provider, so that nobody creates a role by hand.
#
# An application signs in with a token of its user assigned managed identity (workload identity), there
# is no password. For the server that is a role with the name of the identity, tied to the identity by a
# security label of the extension pgaadauth (oid=<object ID of the identity>). That is what the function
# pgaadauth_create_principal does by hand; here it is postgresql_role and postgresql_security_label,
# followed by the grants on the database and its public schema.
#
# A new application: its identity module (like mailbox-identities.tf) and one entry here. A stopped server (the
# power workflow) makes every plan of this repository fail with a connection error: start it first.
locals {
  postgresql_applications = {
    # The mailbox service runs the Flyway migration: it owns the tables and creates the extensions
    # (citext and pg_trgm are trusted extensions, allowed in postgresql.tf).
    mailbox = {
      identity_name = module.mailbox_identity.name
      principal_id  = module.mailbox_identity.principal_id
      databases     = ["mailbox"]
    }

    # The administration service fills, empties and checks the tables of the mailbox service. It does
    # not own them and cannot create anything: what it may do with the tables is granted below.
    administration = {
      identity_name       = module.administration_identity.name
      principal_id        = module.administration_identity.principal_id
      databases           = ["mailbox"]
      database_privileges = ["CONNECT", "TEMPORARY"] # TEMPORARY: the pools of the seed are temporary tables
      schema_privileges   = ["USAGE"]
    }

    # The administration service of the other environment. The experiments run from one environment and read, fill and
    # check the databases of both (verification of a load run, consistency check between source and target), so each
    # server knows the identity of the administration service of the other environment, with the same rights as its own.
    administration_peer = {
      identity_name       = var.peer_administration_identity.name
      principal_id        = var.peer_administration_identity.principal_id
      databases           = ["mailbox"]
      database_privileges = ["CONNECT", "TEMPORARY"]
      schema_privileges   = ["USAGE"]
    }

    # Kafka Connect of the migration experiments (argocd-proto, kafka-connect): the Debezium JDBC sink of iteration 2
    # signs in with the workload identity of its pod and writes the changes of the other environment.
    connect = {
      identity_name       = module.kafka_connect_identity.name
      principal_id        = module.kafka_connect_identity.principal_id
      databases           = ["mailbox"]
      database_privileges = ["CONNECT"]
      schema_privileges   = ["USAGE"]
    }

    # The own consumer of iteration 3 (argocd-proto, migration-consumer): applies the transactions of the source to the tables
    # of this database. It needs no session_replication_role: it applies whole transactions in the order of the commits.
    consumer = {
      identity_name       = module.migration_consumer_identity.name
      principal_id        = module.migration_consumer_identity.principal_id
      databases           = ["mailbox"]
      database_privileges = ["CONNECT"]
      schema_privileges   = ["USAGE"]
    }
  }

  # One entry per application and database.
  postgresql_application_databases = merge([
    for name, application in local.postgresql_applications : {
      for database in application.databases : "${name}/${database}" => {
        application = name
        database    = database
      }
    }
  ]...)
}

resource "postgresql_role" "application" {
  for_each = local.postgresql_applications

  name  = each.value.identity_name
  login = true
  # The memberships are managed here, not with postgresql_grant_role: this resource reads the memberships of the role and
  # removes every one that is not in this list, so a postgresql_grant_role for the same role is undone by the next apply.
  roles = try(each.value.roles, [])

  # The server, and with it the Entra administrator that signs in here, exist first.
  depends_on = [module.postgresql]
}

resource "postgresql_security_label" "application" {
  for_each = local.postgresql_applications

  object_type    = "role"
  object_name    = postgresql_role.application[each.key].name
  label_provider = "pgaadauth"
  label          = "aadauth,oid=${each.value.principal_id},type=service"
}

# Use the database and create tables in it.
resource "postgresql_grant" "database" {
  for_each = local.postgresql_application_databases

  database    = each.value.database
  role        = postgresql_role.application[each.value.application].name
  object_type = "database"
  privileges  = try(local.postgresql_applications[each.value.application].database_privileges, ["CONNECT", "CREATE", "TEMPORARY"])
}

resource "postgresql_grant" "schema_public" {
  for_each = local.postgresql_application_databases

  database    = each.value.database
  role        = postgresql_role.application[each.value.application].name
  schema      = "public"
  object_type = "schema"
  privileges  = try(local.postgresql_applications[each.value.application].schema_privileges, ["USAGE", "CREATE"])
}

# What the administration service may do with the tables and sequences of the mailbox service. The tables
# do not exist yet when this is applied (Flyway creates them when the service starts), so these are default
# privileges: they apply to every table and sequence that the role of the mailbox service creates later in
# the schema. TRUNCATE is what the reset needs; the sequences are set back with setval (UPDATE), because
# RESTART IDENTITY would need their ownership.
resource "postgresql_default_privileges" "administration_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["administration"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "table"
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_default_privileges" "administration_sequences" {
  database    = "mailbox"
  role        = postgresql_role.application["administration"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "sequence"
  privileges  = ["SELECT", "UPDATE"]

  depends_on = [postgresql_grant.schema_public]
}

# What the administration service of the other environment may do with the tables and sequences: the same as its own
# (see administration_tables above). The tables exist already here (Flyway has created them), so, unlike for the own
# role, the grants on them are needed besides the default privileges for what the mailbox service creates later.
resource "postgresql_grant" "administration_peer_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["administration_peer"].name
  schema      = "public"
  object_type = "table"
  objects     = []
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_grant" "administration_peer_sequences" {
  database    = "mailbox"
  role        = postgresql_role.application["administration_peer"].name
  schema      = "public"
  object_type = "sequence"
  objects     = []
  privileges  = ["SELECT", "UPDATE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_default_privileges" "administration_peer_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["administration_peer"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "table"
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_default_privileges" "administration_peer_sequences" {
  database    = "mailbox"
  role        = postgresql_role.application["administration_peer"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "sequence"
  privileges  = ["SELECT", "UPDATE"]

  depends_on = [postgresql_grant.schema_public]
}

# What the JDBC sink may do with the tables: read, insert, update and delete rows, like the application, and nothing
# else (no TRUNCATE, no change of the sequences: they are set by the cutover). The tables exist already here, so the
# grants on them are needed besides the default privileges for what the mailbox service creates later.
resource "postgresql_grant" "connect_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["connect"].name
  schema      = "public"
  object_type = "table"
  objects     = []
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_default_privileges" "connect_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["connect"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "table"
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE"]

  depends_on = [postgresql_grant.schema_public]
}

# The JDBC sink writes the tables of the target in no particular order (every table has a topic of its own), so a row can come
# before its parent. It cannot turn the foreign key checks off here: Azure refuses session_replication_role for it (GRANT SET
# ON PARAMETER and ALTER ROLE ... SET are refused, and a member of azure_pg_admin cannot set it as a startup option either), so
# the role of the sink has no extra membership; the script of iteration 2 drops the foreign keys of the target for the copy and
# validates them after the switch (tool-migration, README).

# What the consumer may do with the tables: read, insert, update and delete rows, and nothing else (no TRUNCATE, no change of
# the sequences: they are set by the cutover). The schema "migration" with the position of the consumer is created by the
# administrators in every run, and they grant the rights on it then.
resource "postgresql_grant" "consumer_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["consumer"].name
  schema      = "public"
  object_type = "table"
  objects     = []
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE"]

  depends_on = [postgresql_grant.schema_public]
}

resource "postgresql_default_privileges" "consumer_tables" {
  database    = "mailbox"
  role        = postgresql_role.application["consumer"].name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "table"
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE"]

  depends_on = [postgresql_grant.schema_public]
}

# The role for the migration experiments: the Entra group that signs in for the restore of iteration 0 (pg_restore as a
# Job) and later for the subscription of iteration 1. Members sign in with the name of the group as the user and their
# own token as the password, so no password exists. It can read and write the data of the mailbox database, which the
# tables owner (the role of the mailbox service) has granted, and nothing else: no DDL, no REPLICATION, no rights on
# other databases. The tables are owned by the role of the mailbox service (Flyway), so the rights come as default
# privileges of that owner, like the ones of the administration service.
resource "postgresql_role" "migration" {
  name  = var.postgresql_migration_group.name
  login = true

  depends_on = [module.postgresql]
}

resource "postgresql_security_label" "migration" {
  object_type    = "role"
  object_name    = postgresql_role.migration.name
  label_provider = "pgaadauth"
  label          = "aadauth,oid=${var.postgresql_migration_group.object_id},type=group"
}

resource "postgresql_grant" "migration_database" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  object_type = "database"
  privileges  = ["CONNECT"]
}

resource "postgresql_grant" "migration_schema" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  schema      = "public"
  object_type = "schema"
  privileges  = ["USAGE"]
}

# The tables and sequences that exist (Flyway has created them) ...
resource "postgresql_grant" "migration_tables" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  schema      = "public"
  object_type = "table"
  objects     = []
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]

  depends_on = [postgresql_grant.migration_schema]
}

resource "postgresql_grant" "migration_sequences" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  schema      = "public"
  object_type = "sequence"
  objects     = []
  privileges  = ["SELECT", "UPDATE"]

  depends_on = [postgresql_grant.migration_schema]
}

# ... and the ones that the role of the mailbox service creates later (a new migration of the schema).
resource "postgresql_default_privileges" "migration_tables" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "table"
  privileges  = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]

  depends_on = [postgresql_grant.migration_schema]
}

resource "postgresql_default_privileges" "migration_sequences" {
  database    = "mailbox"
  role        = postgresql_role.migration.name
  owner       = postgresql_role.application["mailbox"].name
  schema      = "public"
  object_type = "sequence"
  privileges  = ["SELECT", "UPDATE"]

  depends_on = [postgresql_grant.migration_schema]
}
