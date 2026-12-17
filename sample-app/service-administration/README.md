# service-administration

The tool around the experiments of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*. The [mailbox service](/sample-app/service-mailbox) is the application whose database is migrated; this service is what **fills, resets, loads and checks** it:

| | |
| --- | --- |
| **Seed** | Fills an empty database with generated data (users, mailboxes, folders, labels, messages, recipients, attachments) up to a given size. |
| **Reset** | Empties the tables again, so every run starts from the same state. |
| **Stats** | Size of the database, rows and size per table, the sequences. |
| **Load run** | A load generator against the mailbox service. It records every request (`anfragen.csv`) and the phases of the migration (`ereignisse.csv`). |
| **Verification** | Looks for every acknowledged write of a load run in a database: exactly once, with the same content (K3). |
| **Consistency check** | Compares two databases table by table (`konsistenz.csv`: K1, K2, K4, K5). |

The API is the contract [`lib-api-contracts`](/sample-app/api-contracts) (`openapi/administration-api.yaml`, git submodule `contracts/`); the controllers implement the generated interfaces. The load generator calls the mailbox service with the **client that is generated from the other contract** (`mailbox-api.yaml`), so the two services cannot drift apart. Java 25, Spring Boot 4.1. The files are the formats of `ergebnisse/README.md` of the thesis.

## Databases by alias

The service works on databases that are named by an alias (`source`, `target`) and connects to one when it is used for the first time:

| Variable | |
| --- | --- |
| `ADMINISTRATION_DATABASES_<ALIAS>_URL` | JDBC URL, for example `jdbc:postgresql://<server>:5432/mailbox?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin` (passwordless with the workload identity in the cluster) |
| `ADMINISTRATION_DATABASES_<ALIAS>_USERNAME` | In the cluster the name of the managed identity (its role) |
| `ADMINISTRATION_DATABASES_<ALIAS>_PASSWORD` | Only for local runs |
| `ADMINISTRATION_DATABASES_<ALIAS>_POOLSIZE` | Default `8` |
| `ADMINISTRATION_SEED_WORKERS` | Connections that write in parallel when seeding, default `4` |
| `ADMINISTRATION_DATA_DIR` | Where the runs keep their files, default `./data` (`/data` in the image) |

**The rights of the role.** The tables belong to the role of the mailbox service (it runs the Flyway migration). The role of this service is not their owner and not a superuser; it needs `SELECT, INSERT, UPDATE, DELETE, TRUNCATE` on the tables and `SELECT, UPDATE` on the sequences of the schema `public` (`GRANT ALL ON ALL TABLES/SEQUENCES IN SCHEMA public`). That is why the reset does not use `TRUNCATE … RESTART IDENTITY` (that needs the ownership of the sequences): it truncates and sets the sequences back with `setval`. `ANALYZE` after a seed only has an effect on tables that the role owns; the autovacuum does the same a little later.

## The seed

```bash
curl -X POST localhost:8080/api/v1/seed-runs -H 'content-type: application/json' -d '{
  "database": "source", "seed": 1,
  "profile": { "users": 20000, "meanMessagesPerUser": 50, "skew": 0.8,
               "bodyBytes": {"min": 500, "max": 8000}, "attachmentShare": 0.05,
               "attachmentBytes": {"min": 2000, "max": 200000} },
  "stopAtSizeBytes": 10737418240 }'
curl localhost:8080/api/v1/seed-runs/<id>      # status, rows per table, bytes written so far
```

* **The database has to be empty** (409 otherwise): reset it first.
* **The data is made inside PostgreSQL**, a few set-based statements per block of users, in parallel on several connections: ten gigabytes through the mailbox API or row by row through JDBC would take hours. Locally about 100 MB/s (50,000 messages and 1.4 GB in 14 seconds); on the managed server the limit is its storage.
* **It is deterministic.** Every value is a pure function of the seed and the id of the row (a hash), the ids are fixed (the sequences are set behind the highest id at the end, as a restore does it). The same seed and profile give the same database, which is what makes runs comparable.
* **It looks like mail.** The number of messages per user follows a Zipf distribution (`skew`): a few users have many messages, most have few. Messages sit in the inbox, sent, archive, trash, drafts or a user folder (with a sub-folder: a foreign key of the table to itself), 30 % are replies to an earlier message of the same user, 70 % are read, a third has a label, `received_at` is spread over two years. The text is cut from a pool of words, the attachments from random bytes.
* **Row-heavy or byte-heavy** is a choice of the profile: with the defaults (10 % of the messages have an attachment of 5 to 500 KB) about 85 % of the bytes are attachments. For many rows and fewer bytes lower `attachmentShare` and `attachmentBytes` as above (about 8 KB per message: 10 GB are well over a million messages and three times as many recipients).
* `stopAtSizeBytes` stops scheduling blocks when the database has this size; `DELETE /seed-runs/<id>` cancels a run (what was written stays, reset to clean up).

## Reset

```bash
curl -X POST localhost:8080/api/v1/resets -H 'content-type: application/json' -d '{"database":"source","confirm":"RESET source"}'
```

The confirmation has to be `RESET <alias>`. The tables are emptied, the schema and the history of Flyway stay: the mailbox service keeps running and the next id is 1 again. A reset, a seed and a consistency check on one database exclude each other (409).

## Load run

```bash
curl -X POST localhost:8080/api/v1/load-runs -H 'content-type: application/json' -d '{
  "baseUrl": "http://service-mailbox.service-mailbox.svc/api/v1",
  "scenario": { "arrivalRatePerSecond": 50, "duration": "PT30M", "warmup": "PT30S",
                "mix": {"listMessages":40,"getMessage":25,"searchMessages":5,"listFolders":5,"createMessage":15,"updateMessage":8,"deleteMessage":2},
                "users": {"distribution":"zipf","zipfExponent":0.8,"sampleSize":1000}, "requestTimeoutMs": 5000, "maxInFlight": 500, "seed": 1 } }'
curl localhost:8080/api/v1/load-runs/<id>                       # status and summary (p50/p95/p99 of reads and writes, errors by code)
curl localhost:8080/api/v1/load-runs/<id>/requests.csv          # anfragen.csv
curl -X POST localhost:8080/api/v1/load-runs/<id>/events -H 'content-type: application/json' -d '{"event":"schreibstopp"}'
curl localhost:8080/api/v1/load-runs/<id>/events.csv            # ereignisse.csv
```

* **Open loop.** Requests start at the arrival rate whether the earlier ones are answered or not, and the latency is measured **from the planned start**. A system that stalls during the switch-over shows its stall (a closed loop would wait with it and hide it: *coordinated omission*). If more than `maxInFlight` requests are open, the next ones fail at once with the code `limit`: that is a failure of the system under test, not a pause of the generator.
* **The warm-up** runs the load but records nothing. The events (`schreibstopp`, `lag_null`, `umschalten_start`, …) are posted by the migration procedure at every phase; the load run does not make any up.
* **Error codes** in `anfragen.csv`: the HTTP status (`503` is the write freeze), `timeout` (no answer within `requestTimeoutMs`), `io` (connection lost or refused), `limit`. `datenbank` is `quelle` or `ziel`, from the header `X-Database` of the answer, empty if there was none.
* **What the operations do.** The reads list, open and search the messages of users (chosen by the distribution) and read the folders. `createMessage` carries a `clientRef` (`<run>-<n>`) and a content that is hashed; `updateMessage` and `deleteMessage` only touch messages that **this run** created. With no such message yet the request is a list, and is recorded as one.
* The status `completed`, `stopped` or `failed` is set when the files are complete. `DELETE /load-runs/<id>` stops a run.

### Verification

```bash
curl -X POST localhost:8080/api/v1/load-runs/<id>/verifications -H 'content-type: application/json' -d '{"database":"target"}'
```

For every write that was **acknowledged** (201) the message is looked up by `clientRef`: `found` (exactly once, same id, same subject and body), `missing`, `duplicated`, `different`. Writes with no answer (timeout, connection lost) may or may not have happened and are counted as `unknown`. A write that was refused (`4xx`, the `503` of the freeze) did not happen and is not expected. Messages that the run deleted itself are not expected either.

## Consistency check

```bash
curl -X POST localhost:8080/api/v1/consistency-checks -H 'content-type: application/json' -d '{"sourceDatabase":"source","targetDatabase":"target"}'
curl localhost:8080/api/v1/consistency-checks/<id>/konsistenz.csv
```

Per table: the number of rows, a checksum of the content, the primary keys that are missing or additional, the violated foreign keys, and whether the sequence of the target is behind the highest key. The checksum is made of chunks of consecutive keys (the md5 of the md5 of every row in key order, `chunkSize` keys per chunk): a table is read once on each side, and only the chunks that differ are narrowed down to keys. The text of a row is made the same on both sides (UTC, ISO, hex). Foreign keys are read from the catalog of the target and checked with an anti join, so a replication that did not apply them (`session_replication_role = replica`) shows up. The check reads everything: for ten gigabytes expect minutes, not seconds.

Each database is read in **one snapshot** (`REPEATABLE READ`, read only), so a target that is still written is compared as it was at one moment.

**After a migration without a write freeze** (iteration 3b) the target holds rows that the application wrote after the switch. `"excludeTargetWrites": true` leaves them out **on both sides**: their keys are read from `migration.target_writes` of the target (the table that the triggers of the consumer fill, see `docs/i3-design.md` of tool-migration, section 4.2), in the same snapshot, and every query of the check skips them. `excludedKeys` per table (last column `ausgeschlossene_schluessel` of `konsistenz.csv`) says how many keys were left out. The role of this service needs `USAGE` on the schema `migration` and `SELECT` on `migration.target_writes` of the target; without them the check fails with a message that says so. It is no way to hide differences: a row that is changed on the target without a key in `target_writes` is still a deviation. The counters of the mailboxes are not covered by this (the application updates them in the same transaction, so the row of the mailbox is left out); the migration script checks them against the messages.

**In the snapshot of the end of the migration.** The triggers that fill `target_writes` are dropped when the cutover ends (decision C1 of tool-migration), so a check that starts later would see the writes of the application after the drop as deviations. The migration script therefore exports a snapshot of the target just before it drops the triggers (`BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT pg_export_snapshot();`, the session stays open) and passes its id as `"targetSnapshot"`. The check then reads the target in that snapshot (`SET TRANSACTION SNAPSHOT`, the first statement of its transaction): the rows, `target_writes`, the foreign keys. The id has to have the format of `pg_export_snapshot()` (else `400`), the alias of the target has to be the same database, and the exporting transaction has to stay open until the check has finished; if it has ended, the check fails with a message that says so. The role of this service needs no further right for the import. The sequences are not read in the snapshot (PostgreSQL does not version them), so `sequenceOk` is the state at the time of the check.

## Build, test, run

```bash
git submodule update --init          # the contracts (needs read access to the private repository)
mvn verify                           # tests against PostgreSQL 18 in Testcontainers (Docker is needed)
mvn package -DskipTests && docker build -t service-administration .

docker run -d --name pg -e POSTGRES_PASSWORD=pw -e POSTGRES_DB=mailbox -p 5432:5432 postgres:18
docker exec -i pg psql -U postgres -d mailbox < src/test/resources/mailbox-schema.sql
ADMINISTRATION_DATABASES_SOURCE_URL=jdbc:postgresql://localhost:5432/mailbox ADMINISTRATION_DATABASES_SOURCE_USERNAME=postgres \
  ADMINISTRATION_DATABASES_SOURCE_PASSWORD=pw mvn spring-boot:run
```

The tests run the **real role setup**: the tables belong to `mailbox`, this service connects as a role that is not a superuser and has only the grants above. They cover the seed (counts, ids, replies, skew, counters, sequences, determinism, 409 on data), the reset, the stats, the load run (open loop, the CSV formats, events, the 503 of a freeze, a lost service), the verification (found and missing) and the consistency check (equal, missing and additional keys, changed content, a sequence behind, violated foreign keys). The mailbox service is replaced by a small stub that writes into the database.

`src/test/resources/mailbox-schema.sql` is a **copy of `V1__schema.sql` of service-mailbox**. When that migration changes, copy it again (and `Tables`, `SeedSql` and `ConsistencyService` if tables change).

## Limits

* The runs (state, counters) are kept in memory and lost when the service restarts; their **files** (`requests.csv`, `writes.csv`) stay in `ADMINISTRATION_DATA_DIR`. Run one instance.
* One load run at a time. The load generator does not know which database the mailbox service uses: do not reset it during a run.
* The checks cover the schema of the mailbox service (the list of tables is in the code).

## CI

[`ci.yml`](.github/workflows/ci.yml): tests, jar, a build of the image and a start check. The contracts submodule is fetched with a token that can read the private contracts repository (secret `CONTRACTS_TOKEN`, a fine-grained token with read access to `lib-api-contracts` only; it cannot read this repository, so the checkout itself uses the normal workflow token). On a merge to main the image is pushed to the registry (OIDC, the identity is in tf-az-shared). The deployment is in the repositories that own it.
