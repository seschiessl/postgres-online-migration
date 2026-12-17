# Kafka Connect image for the cluster

`quay.io/debezium/connect:3.7.1.Final` (Debezium source connector for PostgreSQL and the Debezium JDBC sink are in it) plus `azure-identity-extensions` 1.3.1, the same plugin and version as the services. The JDBC sink then signs in to Azure Database for PostgreSQL with the **Microsoft Entra token of the pod** (workload identity), no password for the target:

```
connection.url=jdbc:postgresql://<target>:5432/mailbox?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin
connection.username=<name of the identity>
```

The Dockerfile only adds the jars that the image does not have yet, so that no second version of a library of the connector ends up on its class path. Checked in the lab (`docker build -t migration-connect:lab connect`, then the lab with this image): the plugin is found and runs through the credential chain of Azure Identity; it finds no credential on the Mac, in the cluster the workload identity credential is the one that answers. The real sign-in has not been tried yet: it needs the identity and its role in the target.

## In the cluster

CI (`.github/workflows/connect-image.yml`) builds the image for every pull request that changes `connect/` and pushes it as `crshared0000000b.azurecr.io/connect:main` on a merge to main (the identity is `ci_image_pushers` of tf-az-shared). The Deployment is in [argocd-proto](/infrastructure/argocd) (`clusters/proto-target/kafka-connect/`): off by default (0 replicas, the cluster has little memory to spare). Its secrets (the Kafka API key of the account `sa-connect` from tf-confluent, the password of `migration_repl`) come from the Key Vaults with the Secrets Store CSI driver and the workload identity of the pod: nothing secret is in git or created by a script.
