# service-mailbox

The mailbox service: users, each with a mailbox of folders, labels and messages. It is the application whose **PostgreSQL database is migrated** in the prototype of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*: it runs on both sides (PROTO SOURCE and PROTO TARGET), against a managed PostgreSQL flexible server outside the cluster.

Java 25, Spring Boot 4.1, JPA/Hibernate for the entities and `JdbcClient` for set-based statements, Flyway for the schema. The API is the contract [`lib-api-contracts`](/sample-app/api-contracts) (`openapi/mailbox-api.yaml`): the server interfaces are **generated** from it (git submodule `contracts/`), the controllers implement them.

## What it does for the experiments

| | |
| --- | --- |
| **`X-Database` header** | Every answer, also the failed ones, carries the role of the database of this instance (`MAILBOX_DATABASE_ROLE`, `source` or `target`). The load generator records it: the measurements show from which database a request was served. |
| **Write freeze** | `PUT /api/v1/ops/write-freeze` makes every write answer `503` with `Retry-After`; reads and the operations keep working. It is the *Schreibstopp* of a switch-over and counts as downtime in the measurements. In memory only: a restarted instance accepts writes again. |
| **`clientRef`** | A message can carry a key chosen by the caller, unique per mailbox. The load generator finds the acknowledged writes again by it in the target (K3). |
| **Counters** | The mailbox keeps `message_count`, `unread_count` and `used_bytes`, changed in the same transaction as every message write: a lot of `UPDATE`s on hot rows, like a real application. |
| **No password to the database** | In the cluster the JDBC connection signs in with a Microsoft Entra token of the workload identity (`azure-identity-extensions`), see below. |

## The schema is part of the experiment

[`V1__schema.sql`](src/main/resources/db/migration/V1__schema.sql) is built to contain what a real application has and what makes a migration hard (the "Schema-Kompatibilität" of the research diary): identity columns everywhere (sequences, K5), a foreign key graph with cascades and two tables that reference themselves (K4), the extensions `citext` and `pg_trgm` (they have to be allowed on the managed server: `azure.extensions`), an enum type, `jsonb`, `bytea` and large text, a table with a composite primary key, and counters that are updated on every write. Not included on purpose: large objects, generated columns, partitioning, triggers, tables without a primary key.

## Configuration

| Variable | Default | |
| --- | --- | --- |
| `MAILBOX_DB_URL` | `jdbc:postgresql://localhost:5432/mailbox` | JDBC URL. In the cluster with `sslmode=require` and the plugin below. |
| `MAILBOX_DB_USER` | `mailbox` | In the cluster the **name of the managed identity** (that is the name of its role). |
| `MAILBOX_DB_PASSWORD` | empty | Only for local runs. |
| `MAILBOX_DB_POOL_SIZE` | `20` | |
| `MAILBOX_DATABASE_ROLE` | `source` | The value of `X-Database`. |

Passwordless in the cluster: `MAILBOX_DB_URL=jdbc:postgresql://<server>:5432/mailbox?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin`, `MAILBOX_DB_USER=<identity name>`. The plugin finds the token of the workload identity (`DefaultAzureCredential`), or your `az login` on a workstation, and every new connection gets a fresh one. Probes: `/actuator/health/liveness` and `/readiness`, metrics at `/actuator/prometheus`.

## Build, test, run

```bash
git submodule update --init          # the contracts (needs read access to the private repository)
mvn verify                           # tests against PostgreSQL 18 in Testcontainers (Docker is needed)
mvn package -DskipTests && docker build -t service-mailbox .

docker run -d --name pg -e POSTGRES_PASSWORD=pw -e POSTGRES_DB=mailbox -p 5432:5432 postgres:18
MAILBOX_DB_USER=postgres MAILBOX_DB_PASSWORD=pw mvn spring-boot:run
curl localhost:8080/api/v1/ops/status
```

The tests ([`MailboxApiTest`](src/test/java/de/seschiessl/mailbox/MailboxApiTest.java)) cover the lifecycle of users, messages, folders, labels and attachments, the counters, the pagination (no gaps, no duplicates), the search, the cascades, the write freeze and the header.

## CI

[`ci.yml`](.github/workflows/ci.yml): tests, jar, a build of the image and a start check. The contracts submodule is fetched with a token that can read the private contracts repository (secret `CONTRACTS_TOKEN`, a fine-grained token with read access to `lib-api-contracts` only; it cannot read this repository, so the checkout itself uses the normal workflow token). On a merge to main the image is pushed to the registry (OIDC, the identity is in tf-az-shared). The deployment (Argo CD, the identity and the role in the database in Terraform) is in the repositories that own it.

## Moving to a new version of the contracts

```bash
git -C contracts fetch --tags && git -C contracts checkout v0.2.0 && git add contracts
mvn verify          # the controllers have to implement the new interfaces
```
