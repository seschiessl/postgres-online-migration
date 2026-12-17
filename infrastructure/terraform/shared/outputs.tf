output "container_registry_id" {
  value       = module.container_registry.id
  description = "Resource ID of the container registry. Pass it to the kubernetes cluster module in container_registry_ids."
}

output "container_registry_login_server" {
  value       = module.container_registry.login_server
  description = "Login server of the container registry, the host of the image names."
}

# The values of the repository variables AZURE_CLIENT_ID, AZURE_TENANT_ID and AZURE_SUBSCRIPTION_ID of
# the workflows (identifiers, not secrets), keyed by repository.
output "ci_image_github_variables" {
  description = "Values of the repository variables of the workflows that push or read images, keyed by repository."
  value = {
    for repository, module_output in merge(
      { for repository, m in module.ci_image_pusher : repository => m },
      { for repository, m in module.ci_image_reader : repository => m },
      ) : repository => {
      AZURE_CLIENT_ID       = module_output.client_id
      AZURE_TENANT_ID       = module_output.tenant_id
      AZURE_SUBSCRIPTION_ID = var.subscription_id
    }
  }
}
