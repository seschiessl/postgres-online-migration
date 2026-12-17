subscription_id = "0000000b-0000-4000-8000-00000000000b"
location        = "Germany West Central"
location_short  = "gerwestce"
tech_id         = "shared"

# Object IDs of the terraform managed identities of PROTO SOURCE and PROTO TARGET.
acr_pull_assigners = {
  proto-source = "00000010-0000-4000-8000-000000000010"
  proto-target = "00000013-0000-4000-8000-000000000013"
}

github_owner    = "seschiessl"
github_owner_id = 73319152

# Workflows on the branch main that work with the images. The IDs are the numeric repository IDs.
ci_image_pushers = {
  app-administration         = 1467652156
  app-mailbox                = 1464470412
  service-administration     = 1463501963
  service-mailbox            = 1463502029
  tool-migration             = 1468090744 # the image of Kafka Connect with Debezium (connect/), repository connect
  service-migration-consumer = 1470609757 # the own consumer of iteration 3, repository migration-consumer
}
ci_image_readers = {
  argocd-proto = 1458952140
}
