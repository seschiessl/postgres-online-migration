# service-migration-consumer

The own consumer of iteration 3 of the thesis prototype *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*. It reads the
change events that Debezium writes to Kafka and applies **whole transactions of the source** to the target PostgreSQL server in the
order of their commits, with the foreign keys checked. The design is `docs/i3-design.md` in
[tool-migration](/migration); this file says what is built.

## What exists

| Part | State |
| --- | --- |
| `catalog` | The tables of the target from its catalog: columns, primary keys, the order of the foreign keys (parents first). Refuses tables without a key and types whose Debezium encoding needs the schema of the message (`numeric`, `date`, `timestamp` without zone, ...). |
| `apply` | `StatementBuilder` (upsert with `OVERRIDING SYSTEM VALUE`, update, delete, cast of every parameter to its column type), `TransactionApplier` (one transaction of the source = one transaction of the target, strict or tolerant mode with savepoints, retry of deadlocks and lost connections, a transaction that was applied before is skipped), `EventParser` (change and transaction events). |
| `position` | The position of the consumer and the applied transactions, stored in the same transaction as the changes (`migration-schema.sql`). |
| `apply.TransactionAssembler`, `apply.StreamReader` | The stream: assigns the partitions itself, finds topics that Debezium creates later, collects the events of a transaction until the counts of its `END` match, applies it, stores the position; the rows of `migration.marker` (start, end, heartbeat, the probe of the script) are reported and recorded in `migration.marker` of the target with their arrival time (`arrived_at`), in the transaction that applies them, so that the lag of the run is measured the same way as in iterations 1 and 2; the start marker switches from tolerant to strict. Tested with a real Kafka broker. |
| `apply.SnapshotLoader` | The snapshot, in the order of the foreign keys: a table is read when its parents are complete (counts from `TABLE_SCAN_COMPLETED`), self references retry, stops at the first event of the stream in a partition, position and counts stored with the rows, restartable. Tested with a real Kafka broker. |
| `app` | The application: settings (`consumer.*`), the loop (snapshot, then stream; an error is kept in the status and not retried), `GET /status` (phase, mode, snapshot rows, lag, counters, markers), `POST /target-leads` (the cutover without a write freeze: from the next boundary between two transactions the mode is `TARGET_LEADS`, in which the events of rows that the application has written on the target, `migration.target_writes`, are skipped and counted). Tested end to end with Kafka and PostgreSQL. |
| Dockerfile, `.github/workflows/ci.yml` | Like service-mailbox; the push of the image waits for the identity in tf-az-shared. |
| Not yet | The switch to "the target leads" (3b, `target_writes` and the triggers), the heartbeat lag per marker in `replikation.csv`, the Deployment in argocd-proto, the identity and the database role in tf-az-proto-target, the scripts `i3a`/`i3b` in tool-migration. |

## Build and test

Java 25 and Docker (the tests start PostgreSQL 18 with Testcontainers).

```
mvn verify
```
