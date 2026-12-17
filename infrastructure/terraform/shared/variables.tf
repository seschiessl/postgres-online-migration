variable "subscription_id" {
  type        = string
  description = "ID of the shared subscription."
}

variable "location" {
  type        = string
  description = "Azure region of the resources."
}

variable "location_short" {
  type        = string
  description = "Short name of the region, used in resource names."
}

variable "tech_id" {
  type        = string
  description = "Technical ID of the subscription."
}

variable "acr_pull_assigners" {
  type        = map(string)
  description = "Object IDs of the terraform identities of the subscriptions whose clusters pull images from the registry, keyed by an arbitrary static name. Each may assign the role AcrPull on the registry, and no other role there, so that the pipeline of a cluster can let its kubelet identity pull."
  default     = {}
}

variable "github_owner" {
  type        = string
  description = "Owner of the GitHub repositories whose workflows get an identity."
}

variable "github_owner_id" {
  type        = number
  description = "Numeric ID of the GitHub owner (gh api users/<owner> --jq .id), part of the OIDC subject."
}

variable "ci_image_pushers" {
  type        = map(number)
  description = "GitHub repositories whose workflow on the branch main may push images to the registry (role AcrPush), each with its numeric ID (gh api repos/<owner>/<repo> --jq .id)."
  default     = {}
}

variable "ci_image_readers" {
  type        = map(number)
  description = "GitHub repositories whose workflow on the branch main may read images from the registry (role AcrPull), each with its numeric ID. It reads the digest that a tag points to."
  default     = {}
}

variable "tags" {
  type        = map(string)
  description = "Tags added to every resource."
  default     = {}
}
