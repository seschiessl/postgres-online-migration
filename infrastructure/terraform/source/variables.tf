variable "subscription_id" {
  type        = string
  description = "ID of the subscription."
}

variable "tech_id" {
  type        = string
  description = "Technical identifier of the subscription."
}

variable "tenant_id" {
  type        = string
  description = "ID of the Microsoft Entra tenant that signs in to the PostgreSQL server (the same as of the subscription)."
}

variable "postgresql_username" {
  type        = string
  description = "Name of the Entra administrator that the postgresql provider signs in as: the terraform identity of this subscription in the pipeline. On a workstation it is the name of the group of the administrators (PostgreSQL admins PROTO SOURCE), with your own az login, see terraform.tf."
}
