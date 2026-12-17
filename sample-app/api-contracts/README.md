# lib-api-contracts

The OpenAPI contracts of the mailbox application, the test system of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*. The services are built **from** these files: the interfaces of the servers and the client of the load generator are generated, so the contract and the code cannot drift apart.

| Contract | Implemented by | Used by |
| --- | --- | --- |
| [`openapi/mailbox-api.yaml`](openapi/mailbox-api.yaml): users, mailbox, folders, labels, messages (list, search, create, update, delete), attachments, operations | `service-mailbox` | the load generator in `service-administration` (generated client), the web frontend |
| [`openapi/administration-api.yaml`](openapi/administration-api.yaml): seed, reset, stats, load runs with their CSV files, verification of acknowledged writes, consistency checks | `service-administration` | the operator, and the migration procedure that marks the phases of a run |
| [`openapi/common.yaml`](openapi/common.yaml): the error format (RFC 9457), pagination parameters, the header `X-Database` | both | |

## Why the contracts are shaped like this

They are driven by what the thesis measures (`ergebnisse/README.md` of the thesis repository):

- **`X-Database` on every answer** names the database role (`source`/`target`) of the instance that answered. It is the column `datenbank` of `anfragen.csv`: the measurements show from which database a request was served before, during and after the switch-over.
- **Write freeze** (`PUT /ops/write-freeze`): the *Schreibstopp* of the switch-over. Refused writes answer `503` with `Retry-After` and count as downtime, exactly as the requirements define it (V1, V2).
- **`clientRef` on a message** and the verification endpoint answer K3: every acknowledged write must be in the target exactly once. The load generator chooses the key, nobody has to guess it afterwards.
- **Ids are server-assigned 64-bit numbers from sequences.** Logical replication does not carry sequences, that is requirement K5, so the schema has to have them.
- **Seeding bypasses the mailbox API**, and the load generator is **open loop**: see the descriptions in the files, they explain why.
- The CSV files (`anfragen.csv`, `ereignisse.csv`, `konsistenz.csv`) are specified in the descriptions of their endpoints with the **German column names and values of the thesis**. Everything else is English.

There is no authentication: the services are only reachable inside the private network (through the tailnet). A user is named by the id in the path. That is a deliberate limitation of a test system.

## Using the contracts in a service

The services take this repository in as a **git submodule at a release tag** and generate code in their Maven build with the [OpenAPI Generator](https://openapi-generator.tech/):

```bash
git submodule add git@github.com:seschiessl/lib-api-contracts.git contracts
git -C contracts checkout v0.1.0 && git add contracts
```

The configuration is the one that [`check/pom.xml`](check/pom.xml) uses, which is the check that runs on every pull request here: server interfaces (`generatorName` `spring`, `interfaceOnly`, `useSpringBoot4`, `useJackson3`, one interface per tag) and the Java client of the mailbox API (`generatorName` `java`, `library` `restclient`, `useSpringBoot4`, `useJackson3`). Copy the relevant execution into the `pom.xml` of the service and point `inputSpec` at `contracts/openapi/…`.

A CI checkout needs the submodule: `actions/checkout` with `submodules: true` and a token that can read this repository (a private repository is not readable with the workflow token of another one).

## Changing a contract

1. Change the YAML and open a pull request. The check generates and compiles both contracts for Spring Boot 4.1 (Java 25): a contract that does not generate does not get merged. The title of the pull request has to be a Conventional Commit.
2. Merge. The release workflow derives the version from the title: `fix:` patch, `feat:` minor, `feat!:` major (breaking). It tags `vX.Y.Z` and publishes the release with the changelog.
3. The services move their submodule to the new tag and regenerate: a pull request in each.

Changes that break consumers (a removed operation, a new required property, a changed type) are a major version, even before 1.0; keep them rare. Adding an optional property or an operation is a minor version.

## Layout

```
openapi/    the contracts (OpenAPI 3.0.3, one file per API, common.yaml shared)
check/      Maven project that generates and compiles them (CI check; also the reference configuration)
```
