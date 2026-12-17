locals {
  tags = merge(
    {
      tech-id    = var.tech_id
      managed-by = "terraform"
    },
    var.tags
  )

  suffix = "${var.tech_id}-${var.location_short}"
}
