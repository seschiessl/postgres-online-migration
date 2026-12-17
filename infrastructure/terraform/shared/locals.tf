locals {
  tags = merge(
    {
      tech-id    = var.tech_id
      managed-by = "terraform"
    },
    var.tags
  )

  # Built-in role ID of AcrPull.
  acr_pull_role_id = "7f951dda-4ed3-4680-a7ca-43fe172d538d"

  # Attribute-based condition: whoever holds Role Based Access Control Administrator on
  # the registry may only create and delete role assignments of the role AcrPull.
  acr_pull_only_condition = "((!(ActionMatches{'Microsoft.Authorization/roleAssignments/write'})) OR (@Request[Microsoft.Authorization/roleAssignments:RoleDefinitionId] ForAnyOfAnyValues:GuidEquals {${local.acr_pull_role_id}})) AND ((!(ActionMatches{'Microsoft.Authorization/roleAssignments/delete'})) OR (@Resource[Microsoft.Authorization/roleAssignments:RoleDefinitionId] ForAnyOfAnyValues:GuidEquals {${local.acr_pull_role_id}}))"
}
