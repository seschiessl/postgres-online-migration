# Iteration 3: Debezium and an own consumer (design)

Status: 3a and 3b built and measured (series of 5 at 10 GB on 25.11.2026, see `findings.md`). **On 26.11.2026 the end of the cutover in 3b was changed (decision C1, section 4.2 and the handover at the end): the triggers are dropped at the end of the drain, and the checks read a snapshot exported at that moment. Built on 26.11.2026 and tried in the lab (local PostgreSQL 18), not run on Azure yet; the series of 25.11.2026 measured the old behaviour (triggers until the cleanup), so 3b needs a new series.** Reviewed on 23.11.2026 against the requirements of the thesis, the lab, the code of the services and the documentation of Debezium 3.7, Apache Kafka and PostgreSQL 18. On the same day the consumer was changed to apply **whole transactions of the source in the order of their commits** (sections 1 to 3). The lab (`lab/`) is where it is tried first.

The requirement IDs (K3, V2, ...) are those of the draft requirements catalog of the thesis (`recherche/anforderungskatalog_entwurf.md` in the thesis repository). The goals below follow from those requirements and from what iteration 2 leaves open, not the other way round: which requirement an iteration meets is the result of its evaluation.

## What iteration 2 leaves open

Iteration 2 uses the **Debezium JDBC sink** (`io.debezium.connector.jdbc.JdbcSinkConnector`), in the lab and on Azure. The findings below come from the lab; the evaluation of iteration 2 on Azure has to confirm them before the thesis can give them as the reason for iteration 3.

- **Transactions are split up.** A sink writes every topic, that is every table, on its own. The changes of one transaction of the source (a message, its recipients and the counters of the mailbox) reach the target at different times, so until every topic is drained the target shows parts of transactions.
- **Foreign keys only at the end.** For the same reason the sink needs `session_replication_role = replica` (lab): no foreign key is checked while it applies, and the target is consistent only when every topic is drained.
- **No version of a row.** The sink applies every event as it comes. Debezium delivers at least once ("consumers should always anticipate some duplicate events", Debezium docs, PostgreSQL connector, *Kafka Connect process crashes*), so after a restart an older event overwrites a newer state until the newer event comes again. A row that someone else has written on the target is overwritten as well.
- **A write freeze for the cutover**, because of the point before: nothing else may write to the target while the sink still applies events of the source.

## What iteration 3 has to do

| # | Goal | Requirement |
| --- | --- | --- |
| 1 | While the stream runs, the target is a committed state of the source: the consumer applies every transaction of the source as one transaction, in the order of the commits, with the foreign keys checked. | K4 |
| 2 | Nothing is applied twice and nothing is lost when Debezium or the consumer restarts (exactly-once effect). | K1, K3 |
| 3 | The cutover works without a write freeze (step 3b), and what that costs is measured. | V2 (against K2, K3, K4) |
| 4 | A slow target does not hold WAL back on the source. | B1 |
| 5 | It works on the managed target without a superuser and without `session_replication_role`. The tables and the code of the application stay as they are: on the source nothing touches them, on the target the triggers of 3b exist only during the cutover and are dropped at its end. The schema `migration` exists only for the time of the migration. | R1, R2 |
| 6 | Every exit, a failed one too, leaves the source usable and no slot behind, and every run starts from scratch. | B1, B2 |
| 7 | Phase, lag and errors can be seen while it runs. | B3, P2 |

Goal 1 has two exceptions, and both are counted: the transactions that come before the start marker (section 2), and those that arrive after the flip in 3b, when two writers meet (section 4.2). In both the consumer applies the events of a transaction one by one and skips what violates a constraint.

What turns up in the lab and on Azure goes into the research diary of the thesis (categories *Konfiguration*, *Schema-Kompatibilität*, *Umschaltvorgang*).

## Moving parts

- **Publication** on the source for the tables of `public` without `flyway_schema_history`, plus the marker table. The administrators create it as the owner of the tables (like in I1: `migration_repl` is not the owner and cannot create it).
- **Marker table** on the source, `migration.marker (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, name text NOT NULL, created_at timestamptz NOT NULL DEFAULT now())`. The administrators create it as the owner of the tables, so that it can be in the publication, and grant `INSERT` to the migration group and to `migration_repl`. A row in it is an ordinary transaction of the source and arrives in the order of the commits; it marks the start and the end of the stream and measures the lag (section 5). Apart from the publication and the slot, it is the only object that the procedure puts on the source.
- **Debezium source connector** in Kafka Connect (image of the lab, Debezium 3.7.1), signed in as `migration_repl`: a replication connection cannot sign in with an Entra token. The role is a member of the migration group, so it may read the tables for the snapshot. New names in every run (section 7):

  ```json
  {
    "name": "i3-source-<run>",
    "config": {
      "connector.class": "io.debezium.connector.postgresql.PostgresConnector",
      "database.hostname": "10.10.2.4",
      "database.port": "5432",
      "database.dbname": "mailbox",
      "database.user": "migration_repl",
      "database.password": "${file:/secrets/source.properties:password}",
      "database.sslmode": "require",
      "plugin.name": "pgoutput",
      "publication.name": "i3_<run>",
      "publication.autocreate.mode": "disabled",
      "slot.name": "i3_<run>",
      "topic.prefix": "i3-<run>",
      "schema.include.list": "public,migration",
      "table.exclude.list": "public.flyway_schema_history",
      "snapshot.mode": "initial",
      "snapshot.select.statement.overrides": "public.folder,public.message",
      "snapshot.select.statement.overrides.public.folder": "SELECT * FROM public.folder ORDER BY id",
      "snapshot.select.statement.overrides.public.message": "SELECT * FROM public.message ORDER BY id",
      "provide.transaction.metadata": "true",
      "notification.enabled.channels": "sink",
      "notification.sink.topic.name": "i3-<run>.notifications",
      "tombstones.on.delete": "false",
      "heartbeat.interval.ms": "10000",
      "heartbeat.action.query": "INSERT INTO migration.marker (name) VALUES ('heartbeat')",
      "topic.creation.default.replication.factor": "3",
      "topic.creation.default.partitions": "6",
      "topic.creation.groups": "ordered",
      "topic.creation.ordered.include": "i3-<run>\\.(transaction|notifications)",
      "topic.creation.ordered.partitions": "1",
      "topic.creation.ordered.replication.factor": "3",
      "key.converter": "org.apache.kafka.connect.json.JsonConverter",
      "key.converter.schemas.enable": "false",
      "value.converter": "org.apache.kafka.connect.json.JsonConverter",
      "value.converter.schemas.enable": "false",
      "tasks.max": "1"
    }
  }
  ```

  - **Password:** it comes from a Secret through the `FileConfigProvider` of Kafka Connect, so that it is not stored in plain text in the configuration topic in Confluent Cloud.
  - **One partition for transactions and notifications:** the transaction topic carries the order of the commits, so it must have exactly one partition.
  - **Heartbeat:** it writes a marker every 10 s. That keeps the slot moving and gives a running measure of the lag.
  - **Tombstones:** `tombstones.on.delete=false` saves the empty record that otherwise follows every delete.
- **Topics:**
  - **One per table**, with the primary key as the message key, so that all events of a row are in one partition and in order (as long as the number of partitions does not change during a run). Every event carries `op` (`r` snapshot, `c`, `u`, `d`), `after`, `before` (only the key, with the default replica identity) and in `source` the values `lsn`, `txId`, `ts_ms` and `snapshot`. The events of the stream also carry `transaction` (`id`, `total_order`, `data_collection_order`); the snapshot events do not.
  - **The transaction topic** (`i3-<run>.transaction`) carries a `BEGIN` and an `END` event for every transaction, in the order of the commits. The `END` event carries the number of events in total and per table (Debezium docs, PostgreSQL connector, *Transaction metadata*).
  - **The notification topic** carries, among others, `TABLE_SCAN_COMPLETED` for every table of the snapshot with the exact number of rows read (`total_rows_scanned`) and `COMPLETED` at its end (Debezium docs, *Notifications*).
- **Confluent Cloud** as the broker.
- **The consumer** (`service-migration-consumer`, Java 25, Spring Boot 4 like the services) in the TARGET cluster. It reads these topics and writes to the target with the workload identity of its pod.
- **Helper objects on the target**, schema `migration`, created by the administrators in every run:
  - `apply_state` and `applied_tx`: the position of the consumer (section 3);
  - `snapshot_state`: the rows applied per table (section 2);
  - for 3b, `target_writes` with a trigger on every table (section 4.2).

## 1. Applying a transaction of the source

For every `END` in the transaction topic, the consumer collects the events of that transaction (section 3). It applies them in `total_order` as **one transaction of the target**, in the default `origin` mode, with foreign keys and cascades as the application has them. The marker table is not written to the target; a marker event only tells the consumer that a marker has arrived (section 5).

**Why this needs neither `replica` nor retries.** Before a transaction is applied, the target is the state of the source before that transaction. So every foreign key is satisfied when it is checked. A cascade or a `SET NULL` on the target changes exactly the rows that it changed on the source. The events of those rows, which the source has written to the WAL as well, then find nothing left to do (the delete deletes nothing, the update sets the same values). An insert of a row in the same statement as its parent but before it would fail; the application does not do that (every statement inserts one kind of row, the parent first).

**Statements.** They are generated per table from the catalog of the target (columns, types, key, identity columns) and cached.

- `c`, `u`, `r`: `INSERT ... OVERRIDING SYSTEM VALUE ... ON CONFLICT (<key>) DO UPDATE SET <every column but the key> = EXCLUDED.<column>`. `OVERRIDING SYSTEM VALUE` is needed for the `GENERATED ALWAYS` identity columns (the Debezium JDBC sink of iteration 2 does the same, see the lab). The key is not in the `SET` list, because a `GENERATED ALWAYS` column cannot be updated.
- `d`: `DELETE ... WHERE <key>`, with the key from `before`.
- **Values:** Debezium sends `jsonb` as a JSON string, the enum and `citext` as text, `timestamptz` as an ISO 8601 string and `bytea` as bytes (Base64 in JSON). Every parameter is cast to the type of its column in the target (`CAST(? AS recipient_kind)`, `CAST(? AS jsonb)`, ...), so the consumer needs no schema in the messages.
- **Unchanged large values.** With the default replica identity, an `UPDATE` does not carry a TOASTed value that it did not change. Debezium puts the placeholder `__debezium_unavailable_value` in its place, for `bytea` its bytes (Debezium docs, PostgreSQL connector, *Toasted values*).
  - The application makes such updates: `UPDATE message SET has_attachments = true, size_bytes = ...` when an attachment is added, and the `SET NULL` of `in_reply_to` when a message with replies is deleted. With the default seed profile, bodies have up to 8 kB and attachments up to 500 kB, so many of them are TOASTed.
  - **A column with the placeholder is left out of the `SET` list**; writing it would put the text `__debezium_unavailable_value` into `message.body`. In strict mode the row of an update is always there, so leaving the column out is enough.
  - The load of the experiments does not make these updates (it creates, marks and deletes its own messages), so the lab has to test them with large bodies. The JDBC sink of iteration 2 needs the same test.
  - The alternative, `REPLICA IDENTITY FULL` on the source, changes the source and makes every update write the whole row to the WAL.

**Strict mode** (from the start marker to the flip) applies a transaction whole:

| Error | What the consumer does |
| --- | --- |
| `40001`, `40P01`, class `08`, `57P01`, `53300` (serialization failure, deadlock, lost connection, expired token, too many connections) | the whole transaction again after a short pause |
| anything else, `23503` and `23505` included | stop the consumer with the transaction in the log; the run fails |

In strict mode an integrity violation cannot come from the order, because the target is the state of the source before the transaction. It means an error of the procedure, a type the statement does not handle, or an application that writes rows in an order that this design excludes. Nothing waits and nothing is retried in the hope that it resolves itself.

**Tolerant mode** (before the start marker, section 2, and after the flip in 3b, section 4.2) applies the events of a transaction one by one inside one transaction of the target, each behind a savepoint:

- An event that violates a constraint (`23503`, `23505`) is rolled back to its savepoint, skipped and counted.
- An update with a placeholder for a row that is not there is skipped and counted.
- In 3b, an event of a row that the application has written on the target is skipped (section 4.2).
- The rest of the transaction is committed together with the position.

## 2. The snapshot

Debezium reads the tables first and streams afterwards (Debezium docs, PostgreSQL connector, *Snapshots*), so in every partition the snapshot events come before the events of the stream. The consumer loads the whole snapshot before it applies the first transaction of the stream.

**In the order of the foreign keys, with the checks on.**

- **Order of the tables:** the consumer derives it from the catalog of the target (`pg_constraint`): `app_user`, `mailbox`, `folder`, `label`, `message`, then `message_recipient`, `message_label`, `attachment`.
- **Reading:** it reads the topics of the tables whose parents are complete and pauses the others. Their events wait in Kafka, not in memory, whatever order Debezium reads the tables in.
- **When a table is complete:** when the consumer has applied as many rows as `TABLE_SCAN_COMPLETED` reports for it. Counting does not depend on when the notification arrives.
- **Self references** (`folder.parent_id`, `message.in_reply_to`): Debezium reads these two tables ordered by id (`snapshot.select.statement.overrides`), and a parent always has a lower id than its children here (a reply refers to an existing message, a folder is created under an existing one, and folders are not moved; the seed of the administration service keeps to the same rule). The rows of a table are spread over the partitions, though, so a child can come before its parent from another partition. Such a row goes to a short list that is tried again every second and once more when the table is complete.
- **Batches:** some hundred rows per transaction (a multi-row `INSERT` or `COPY`), one connection per partition of the tables being loaded. The position of the partition and the rows applied per table (`migration.snapshot_state`) are stored in the same transaction, so a restart of the consumer continues where it stopped.
- **A new snapshot:** if Kafka Connect restarts during the snapshot, Debezium takes a new snapshot (Debezium docs, *Snapshots*). The counts no longer match, the consumer stops, and the run is repeated.

**Where snapshot and stream meet.** The stream begins at a WAL position that Debezium reads before it reads the tables (*Snapshots*, steps 2 and 3). For `snapshot.isolation.mode=repeatable_read` the docs say that records "can appear twice", once in the snapshot and once in the stream. Whether the default (`serializable`) on a new slot uses the exported snapshot of the slot, so that nothing appears twice, is not documented; the lab checks it in the log of Kafka Connect.

The design does not depend on it:

- The script inserts the **start marker** as soon as the consumer reports the first snapshot event. Debezium takes its snapshot before it reads the first table, so the marker is committed after the point of the snapshot.
- Every transaction of the stream before the start marker is applied in tolerant mode, every one after it in strict mode.
- This is correct. A transaction before the marker is either in the snapshot already (then nothing of it is needed, and what fails can be skipped) or it is not (then the target before it is the state of the source before it, and nothing fails).
- An event that fails because the snapshot is ahead (an insert into a folder that a later transaction of the same window deleted) has a later event in the same window that settles its row (the delete of that row by the cascade).
- The number of events skipped there (`uebersprungen_vor_start`) is part of the result; with an exported snapshot it is 0.

## 3. Order, duplicates and the stored position

**Order.**

- The transaction topic has one partition, so its `END` events come in the order of the commits.
- The events of a transaction are in the table topics, and in every partition they come after those of all earlier transactions.
- For the next `END` the consumer takes, from the front of the partitions of the tables that the `END` names, the events with that transaction id until the counts per table match.
- It reads ahead and keeps the events of later transactions in a buffer, which it limits by pausing partitions.
- Debezium writes the id as `txID:LSN`, and the LSN part differs between `BEGIN` and `END` (example in the Debezium docs). The consumer therefore matches by the `txID` (`source.txId`); the lab checks which id the events carry.

**Stored position.** In the same transaction of the target as the changes, the consumer stores:

- the offset of the `END` in the transaction topic,
- the next offset of every table partition,
- the transaction id (`migration.applied_tx`).

This is the pattern of the Kafka docs for an external system, "letting the consumer store its offset in the same place as its output" (Kafka docs, *Message Delivery Semantics*): changes and position are committed together or not at all. On a start the consumer assigns the partitions itself (no consumer group, no rebalancing) and goes to the stored positions. After a restart of the consumer nothing is applied twice and nothing is left out. The offsets that it also commits to Kafka are only for monitoring.

**Duplicates from Debezium.** After a crash Debezium sends again what came after its last committed offset (Debezium docs, *Kafka Connect process crashes*), that is `BEGIN`, events and `END` of transactions that the consumer may have applied already.

- An `END` or an event whose transaction id is in `applied_tx` is skipped.
- Inside a transaction, events are made unique by `source.lsn`.
- If the events of a transaction still do not match the counts of its `END`, the consumer stops instead of guessing. The lab tests what Debezium 3.7 sends after a crash in the middle of a transaction (all events again? with which counts?), and the rule is adjusted to it.

**Why the order of the commits.** It is the order in which the changes of the source became visible, so applying the transactions in it walks the target through the same committed states as the source. The LSN of a single change does not give that order: it is the position of the change, not of its commit.

**Cost.** The transactions are applied one after the other, not one stream per partition. At the load of the experiments (20 requests/s, about a quarter of them writes) that is a few transactions per second. The backlog that builds up during the snapshot is applied after it; how long that takes is measured (from `anfangskopie_ende` until `consumer_lag_ms` is small again).

## 4. Cutover

### 4.1 With a write freeze (3a)

The same cutover as in I1, so that the downtime is that of the procedure:

1. The consumer has applied the start marker, so the snapshot is in the target, and its lag is small.
2. Freeze the writes of the source.
3. **Drain:**
   - Wait until the mailbox service has no write transaction open on the source (`pg_stat_activity.backend_xid IS NOT NULL` for its role, twice in a row a second apart; the reads go on and do not count). A request that has passed the freeze filter but not written yet has no `backend_xid`; exact would be a counter of the write requests under way in the freeze filter of the service, a small addition to `/ops/write-freeze`.
   - Then insert the end marker and wait until the consumer has applied it. In the order of the commits, everything before the marker has been applied then.
4. Copy the values of the sequences (like I1), count the rows of both sides, export a snapshot of the target (a session of the administrators opened before the freeze: `BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT pg_export_snapshot();`, decision of 26.11.2026, the same for I0 to I2), switch the router, run the consistency check in that snapshot (section 5), clean up (section 7).

### 4.2 Without a write freeze (3b)

The router (nginx) flips from source to target while both are written. This is the hard part, and these are the problems that come with it, with what the design does about each.

1. **Rows written on both sides.** After the flip the application writes to the target, while the requests that were under way on the source still commit there, and their transactions arrive afterwards.
   - **How long that takes** is not bounded by the 5 s of the load generator: that is the timeout of the client, nginx waits up to 60 s (`proxy_read_timeout`), and the service finishes a request even when nobody waits for it any more. So the end of the writes on the source is **observed, not assumed**: after the flip the source is frozen as well (a request that still reaches it gets the `503`), and the drain waits as in 4.1.
   - **The target wins.** LSNs of two servers cannot be set against each other. While the migration runs, a trigger on every table of the target writes `(table, pk)` to `migration.target_writes` for every row that the application writes. It does nothing for the session user of the consumer.
   - **Trigger and rights:** the trigger function is `SECURITY DEFINER` and belongs to the administrators, so the role of the application needs no rights on `migration`. The administrators create the triggers before the flip as owners of the tables, like the publication. The cascades of the application fire the trigger on the child tables too, so their rows count as written on the target.
   - **What the consumer does with late transactions:** it applies them in tolerant mode (section 1). It skips the events of rows in `target_writes` (`konflikte_uebersprungen`) and the events that violate a constraint because of what the application did on the target (`konflikte_verletzt`), and applies the rest.
   - **Consequences:** a late transaction of the source can therefore arrive only in part. Last writer wins at the granularity of a row, and "last" means "the target after the flip". Both are counted and break K4 for those transactions.
   - **R2 (decision C1, 26.11.2026):** the triggers change the tables of the application on the target, so they exist only during the cutover. The cutover ends when every change of the source has arrived in the target (definition in chapter 2.2 of the thesis), that is when the consumer has applied the end marker. At that point the script exports a snapshot of the target and then drops the triggers; the checks read that snapshot (section 5). `target_writes` itself stays in the schema `migration` until the cleanup, because the consumer and the checks read it.
2. **Identity columns.** Before the flip the administrators set the target sequences **ahead of the source** (the value of the source plus a margin, for example 1,000,000, with `setval(pg_get_serial_sequence(...))`), so that a row that the application creates on the target cannot get the id of a row that was created on the source a moment before the flip and has not arrived yet. The margin has to be larger than the ids that the source hands out until the end of the drain; 1,000,000 is far above that. The consumer does not touch the sequences, and K5 (each sequence above the highest key) holds.
3. **References to rows that have not arrived.** A request on the target can refer to a row that a request on the source created just before the flip and that is still on its way (the client got the id from the source). It fails in the application with a foreign key violation or a 404. The lag at the flip decides how likely that is, so **the flip waits for a small lag** (default 500 ms, section 5), and the number of failed requests of the run is the honest measure of this window.
4. **Counters that both sides change.** `mailbox.message_count`, `unread_count` and `used_bytes` are updated by the application with every message. A row that both sides change in the window ends up with the value of one of them, not the sum: a **lost update** on a few mailboxes. This is a property of last-writer-wins, not a bug of the consumer, and the thesis should state it. It can be counted exactly: on the source, `message_count` is the number of messages of the mailbox, `unread_count` the number of unread ones and `used_bytes` the sum of `size_bytes` after every commit (the service changes them in the same transaction, the seed sets them so). Every mailbox of the target that breaks this after the drain is a lost update.
5. **Mitigation, if the lost updates are not acceptable: cut over per mailbox.** The paths of the API contain the user. The router could send the users in batches (by a map on the user id) and hold the requests of one user for the few milliseconds that the user's transactions need to arrive. There would be no global freeze and no row written on both sides. It is more work in the router and is **not part of the first version**.

The cutover therefore runs like this:

1. The consumer has applied the start marker, and its lag is small.
2. The target sequences are set ahead, and `target_writes` and the triggers are installed.
3. The consumer is told that the target leads from now on. It switches to tolerant mode at the next transaction boundary and confirms.
4. The flip, then the freeze of the source.
5. The drain (section 4.1, step 3): the consumer has applied the end marker.
6. **End of the cutover (C1):**
   - A session of the administrators on the target opens `BEGIN ISOLATION LEVEL REPEATABLE READ` and calls `pg_export_snapshot()`. It reads nothing else and stays open until the checks are done (the snapshot can be imported only while the exporting transaction lasts; PostgreSQL 18 docs, 9.28.5).
   - Then the triggers are dropped. `DROP TRIGGER` takes `SHARE ROW EXCLUSIVE` on the table and so waits for the open write transactions of the application and holds new ones for that moment. To keep a long transaction from queueing every write behind the drop, it runs with a short `lock_timeout` (for example 2 s) and is retried.
   - Event `trigger_entfernt` (section 5): the cutover in the sense of the thesis is over.
   - Every write of the application up to the snapshot is in `target_writes` of the snapshot, because the triggers were still there. Writes after the snapshot are not visible to the checks.
7. The checks (section 5) in the exported snapshot, then the exporting session is closed.
8. The cleanup (section 7).

## 5. Measurement

- **Phases** in `ereignisse.csv`, through the administration service as in I1:
  - `anfangskopie_start`: connector created;
  - `anfangskopie_ende`: snapshot loaded, every table at its count;
  - `schreibstopp`: in 3a; in 3b the freeze of the source after the flip, with a detail;
  - `lag_null`: end marker applied;
  - `umschalten_start`, `umschalten_ende`, `abbruch`;
  - in 3b also `trigger_entfernt` (C1): snapshot exported and triggers dropped, the end of the cutover in the sense of the thesis. `umschalten_ende` keeps its meaning (the router points to the target), because `lib/run-summary.py` takes the downtime as the span from `schreibstopp` to `umschalten_ende`. In 3b `schreibstopp` comes after `umschalten_ende`, so that span is empty; moving `umschalten_ende` behind the drain would turn the drain into a downtime that no request sees.
- **Markers:** a row in `migration.marker` on the source, inserted by the script (start, end) or by the heartbeat of Debezium every 10 s. It is an ordinary transaction, so "marker applied" means "everything committed before it is in the target", without counting records. The time from `created_at` to the moment the consumer applies it is the lag from end to end, including the time that Debezium needs (clocks of the server and of the pod, both kept by Azure).
- **Lag of the consumer:**
  - `consumer_lag_tx`: the transactions whose `END` has been read but which are not applied yet, plus the records of the transaction topic not fetched yet;
  - `consumer_lag_ms`: the age of the oldest of those transactions, by the `ts_ms` of its `END` (the commit on the source); 0 if there is none.
- **`replikation.csv`** every 10 s:
  - the columns of I1 (the same query on the slot of Debezium);
  - plus `consumer_lag_tx`, `consumer_lag_ms`, `marker_lag_ms`, `uebersprungen_vor_start`, `konflikte_uebersprungen`, `konflikte_verletzt`.

  **In I3 `lag_bytes` of the slot is not the replication lag.** The slot is confirmed when Kafka Connect commits the offsets of the connector, so it shows how much WAL the source keeps (B1, `zurueckgehalten_bytes`), not how far the target lags behind. The replication lag is `consumer_lag_ms` and `marker_lag_ms` (P2). For the same reason the check "the slot has caught up" of I1 does not work here.
- **Status of the consumer:** `GET /status` (JSON) with mode, positions, lag, counters and the markers applied, and the call that switches to "the target leads". The script reaches it through `kubectl`, like the router.
- **Checks in 3a:**
  - as in I1: row counts in the freeze, the acknowledged writes (K3), the consistency check (on the target in the snapshot exported before the router switch, so that the writes of the application after the switch are not seen);
  - K4 also during the stream: the foreign key violations of the target (query of the consistency check) at a point in the middle of the run are 0.
- **Checks in 3b:**
  - the acknowledged writes (K3, unchanged: the check looks into the target);
  - the consistency check between source and target **without the keys in `migration.target_writes`** (the target has newer rows; option `excludeTargetWrites` of the administration service), **on the target in the snapshot exported at the end of the drain** (C1, new option for the snapshot id). Without it, writes of the application between the drop of the triggers and the check would be missing in `target_writes` and show up as deviations of K1 and K2. The source needs no snapshot: it is frozen;
  - the foreign key violations of the target (K4), in the same snapshot;
  - the counters of section 4.2, point 4;
  - the counters of the consumer.

## 6. Where it runs and what it needs

- **The consumer:** a Deployment in the TARGET cluster with `replicas: 1` and the workload identity `id-migration-consumer` (identity, federated credential and role in the target are still to be created with Terraform, like the other roles).
  - **Database connection:** like that of service-mailbox. An Entra token through `azure-identity-extensions` (`authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin`), the Hikari `max-lifetime` below the validity of a token, and a pool large enough for the batches of the snapshot.
  - **Kafka:** a plain `KafkaConsumer` with assigned partitions, auto commit off and `seek` to the positions of section 3.
- **Rights:**

  | Who | Rights |
  | --- | --- |
  | consumer, on the target | `SELECT`, `INSERT`, `UPDATE`, `DELETE` on the tables of `public`; `USAGE` on `migration`; `SELECT`, `INSERT`, `UPDATE` on `apply_state`, `applied_tx`, `snapshot_state`; `SELECT` on `target_writes`. No `session_replication_role`. |
  | administrators, in every run | on the source: schema `migration` with the marker table and its grants, the publication (all as the owner of the tables), and `pg_stat_activity` with the state of other sessions (needs `pg_read_all_stats`); on the target: schema `migration`, the trigger function and the triggers (as owners of the tables), `setval` of the sequences |
  | `migration_repl`, on the source | as now (`REPLICATION`, reading through the migration group), plus `INSERT` on `migration.marker` for the heartbeat |

- **Kafka Connect:**
  - **Deployment:** in the TARGET cluster with the image of the lab (`quay.io/debezium/connect:3.7.1.Final`), in distributed mode with its three internal topics in Confluent Cloud (replication factor 3).
  - **`offset.flush.interval.ms`:** 10 s instead of the 60 s default, for less WAL kept back on the source and fewer duplicates after a restart (B1).
  - **SASL_SSL:** the API key comes from a Secret and has to be set three times, for the worker, `producer.` and `consumer.` (Kafka Connect docs, *Running Kafka Connect*).
  - **Network:** Connect reaches the source over the peering (10.10.2.4) and Confluent Cloud over the internet. A connector managed by Confluent Cloud cannot be used: the server only has a private address (delegated subnet), and Confluent Cloud would need private networking to reach it.
- **Confluent Cloud:**
  - **Cluster and topics:** a cluster with an API key; Connect creates the topics (`topic.creation.*`, replication factor 3, one partition for the transaction and the notification topic).
  - **Message size:** the largest message is the largest attachment in Base64 (500 kB become about 670 kB with the default seed profile). That is below the 1 MB of `max.request.size` of the producer; a profile with larger attachments needs a higher limit in the producer and in the topics.
  - **Volume:** the data set passes Confluent Cloud twice per run (in and out) and is larger as JSON than in the database. Check the limits and the cost of the cluster type before a series.

**Prerequisites to test on Azure first:**

1. The administrators can create the marker table as the owner of the tables, put it into the publication and grant `INSERT`.
2. Kafka Connect in AKS reaches Confluent Cloud and the source, and Debezium creates its slot as `migration_repl` with the publication of the administrators.
3. `GRANT SET ON PARAMETER session_replication_role` is no longer needed for I3. Iteration 2 still needs it for its sink.

## 7. Cleanup and reset

On every exit, a failure or a kill included (trap as in I1):

- delete the connector (then its slot is no longer active);
- drop the slot, the publication and the schema `migration` of the source;
- stop the consumer (scale to 0);
- delete the topics (tables, transactions, notifications);
- drop the schema `migration` of the target once the checks have run (in 3b the triggers are gone already, section 4.2; on an abort before that, the schema drop removes them with the function);
- close the session that exported the snapshot, if it is still open.

A slot that nobody reads holds the WAL of the source back until the disk is full: `max_slot_wal_keep_size` cannot be set on this service (see tf-az-proto-source), and Azure switches the server to read-only when its storage is nearly full (95 %).

Every run uses new names for the connector, the slot, the publication and the topic prefix (`i3-<run>`, in slot and publication `i3_<run>`). Kafka Connect keeps the offsets of a connector under its name: a connector with the name of an earlier run would find the old offset and take no snapshot. The reset of the target by the administration service empties the tables of the application, not the schema `migration`.

## 8. Open points

1. **What Debezium 3.7 does, to check in the lab before building on it:**
   - which transaction id the events carry, against `BEGIN` and `END`;
   - whether the snapshot on a new slot uses the exported snapshot of the slot (log of Kafka Connect);
   - whether `total_rows_scanned` equals the snapshot events of a table;
   - what Debezium sends after a crash in the middle of a transaction.
2. **Iteration 2 is decided:** the Debezium JDBC sink, in the lab and on Azure. The exposé names the Confluent JDBC Sink Connector, so the thesis has to name the change and give its reasons:
   - The Debezium sink takes Debezium's events as they are. The Confluent sink reads flat records, so it needs the transformation `ExtractNewRecordState`, and it deletes only on a record with an empty value (`delete.enabled=true` with `pk.mode=record_key`).
   - The Debezium sink writes `OVERRIDING SYSTEM VALUE` itself (lab). The PostgreSQL dialect of the Confluent sink writes `INSERT ... ON CONFLICT ... DO UPDATE` without it (dialect description of kafka-connect-jdbc), and PostgreSQL refuses an explicit value in a `GENERATED ALWAYS` identity column, which every table of the mailbox service has. Not tested with the Confluent sink.
   - License: Apache 2.0 for the Debezium sink, the Confluent Community License for the Confluent sink.
3. **Throughput of the snapshot.**
   - **Size:** 10 GB are 7000 users with 50 messages each: about 1.5 million rows (350,000 messages with recipients, labels and attachments; an estimate from the seed profile), most of the bytes in the attachments.
   - **Order:** the order of the foreign keys makes the child tables wait for their parents, and the attachments for all messages.
   - **Reference:** I1 copied 1 GB in 48 s (series of 23.11.2026).
   - The time of the snapshot and of the backlog after it is part of the result; measure it in the lab first.
4. **Converter.** The consumer takes the types from the target, so JSON without the schema in every message is enough and much smaller. Avro with the schema registry of Confluent Cloud would be smaller still, if iteration 2 sets it up anyway.
5. **3a and 3b in the thesis (proposal, to agree with the supervisor).**
   - **3a is required.** It is iteration 3 with the same cutover as I1 and I2, and it is measured in the series with them.
   - **3b is the second pass of the design cycle inside iteration 3.** It changes only the cutover, because the formative evaluation of 3a is expected to show the write freeze as the remaining cause of downtime.
   - **Date:** 3b is built only if the series with 3a stands by a date set beforehand. Otherwise it stays a demonstration in the lab and an outlook.

## Plan

1. **Lab:** the consumer against the lab databases (unit and integration tests with Testcontainers against `V1__schema.sql`). Before that, the questions of section 8, point 1. Tests:
   - a snapshot while the source takes writes (tolerant mode before the start marker, `uebersprungen_vor_start`);
   - the snapshot in the order of the foreign keys with the counts of the notifications, the self references in several partitions;
   - transactions over several tables (a message with recipients and counters, a deleted folder with its messages), and the foreign key violations of the target in the middle of the stream are 0;
   - bodies above 8 kB and an attachment added afterwards (placeholder), and a deleted message with replies (`SET NULL`);
   - the consumer and Kafka Connect restarted in the middle, Kafka Connect also in the middle of a transaction;
   - after each test the checksums of `compare.sh` are equal.
2. **Azure:** the prerequisites of section 6.
3. **Iteration 3a:** the consumer with the write freeze (section 4.1).
4. **Iteration 3b:** the cutover without the freeze (section 4.2), with the same load and the same checks.

## Changes

Review (23.11.2026):

- **Large values:** the placeholder of unchanged TOASTed values, `OVERRIDING SYSTEM VALUE`, casts of the types, no tombstones.
- **End of the source writes:** observed, not taken as the 5 s of the load generator (nginx waits 60 s); the counter check for lost updates.
- **Measurement:** markers and the lag of the consumer; `lag_bytes` of the slot is not the replication lag; the checks for 3b.
- **Kafka Connect and Confluent Cloud:** `offset.flush.interval.ms` is a setting of the Kafka Connect worker; new names per run, because an old offset would skip the snapshot; settings for Confluent Cloud; the cleanup.
- **Framing:** the goals are tied to the requirements of the thesis, and iteration 2 is described by its findings.

Per transaction (23.11.2026):

- **Apply:** the consumer applies whole transactions of the source in the order of their commits (transaction topic with one partition) and stores its position in the same transaction of the target. That replaces the version per row, the retry set and the deletes in `replica`. `session_replication_role` is no longer needed.
- **Snapshot:** loaded in the order of the foreign keys, with the counts of the notifications of Debezium.
- **Start marker:** a marker table on the source gives the start marker and the lag. Before the start marker, and after the flip in 3b, transactions are applied event by event and what violates a constraint is counted.
- **Iteration 2:** uses the Debezium JDBC sink in the lab and on Azure (decision of 23.11.2026); the exposé names the Confluent JDBC Sink Connector.

End of the cutover in 3b (26.11.2026, decision C1):

- **R2 in the thesis** (chapter 4.2): the tables and the code of the application stay unchanged; helper objects on the target, triggers included, are removed when the cutover ends. The triggers of 3b therefore go at the end of the drain, not at the cleanup. **Open:** the schema `migration` of the target (`target_writes`, `apply_state`, ...) stays until the checks have run, in every iteration; the wording of R2 in the thesis has to allow that or the schema has to go earlier.
- **Checks:** read the target in a snapshot exported just before the triggers are dropped, so that `target_writes` covers every write of the application that the checks see.
- **Goals:** goal 5 rewritten, B4 removed from goal 6 (the thesis dropped B4; repeatability is part of the method in chapter 3).

## Handover (26.11.2026): building C1

**Built (26.11.2026), pull requests open:** lib-api-contracts (`targetSnapshot`, and the event `trigger_entfernt`, which the contract did not have: an unknown event is a `400` and ends the run), service-administration (`SET TRANSACTION SNAPSHOT` as the first statement of the target transaction, Testcontainers test), tool-migration (`snapshot_export`, `triggers_drop`, `tgt_in_snapshot`, `snapshot_close` in `lib/checks.sh`; the step 4c and the checks in the snapshot in `i3-debezium-consumer.sh`). Tried in the lab against PostgreSQL 18 with bash 3.2: the drop is retried after a lock timeout, the snapshot hides the writes after the export, the import fails once the session is closed, triggers that cannot be dropped fail the run. Still open: points 4 and 5 below (the run on Azure needs the merged contracts released as v0.3.0 and the service deployed with them). The rest of this section is the handover as written.

For the next session in this workspace. The series of 25.11.2026 is complete; nothing runs. Branch from `main`.

**What to build.**

1. **`lib-api-contracts`:** an optional field `targetSnapshot` (string, the id from `pg_export_snapshot()`) in the request of the consistency check, next to `excludeTargetWrites` (both in the prepared pull requests, see `findings.md`, point 4 of the open steps).
2. **`service-administration-work`** (branch `feat/exclude-target-writes`), `ConsistencyService`:
   - if `targetSnapshot` is set, the target connection runs `SET TRANSACTION SNAPSHOT '<id>'` right after `setTransactionIsolation(REPEATABLE_READ)` (around line 198) and **before any other statement**, the reads of the catalog and of `target_writes` included. Bind the id as a literal after checking it against `^[0-9A-F]+-[0-9A-F]+-[0-9]+$`; the command takes no parameter;
   - check that the pool runs no test query at the start of a transaction (Hikari with JDBC4 `isValid` does not, a `connection-test-query` would);
   - the role of the service needs nothing new for the import; it must be the same database. A test with Testcontainers: export in one connection, write a row in a third connection, the check in the snapshot does not see it.
3. **`i3-debezium-consumer.sh`**, branch `i3b` after `drain_and_end` (around line 403):
   - open a lasting `psql` session of the administrators on the target (`coproc` or a FIFO), `BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT pg_export_snapshot();`, keep the id;
   - drop the triggers `i3b_target_writes` with `SET lock_timeout = '2s'`, retried a few times; `die` if they stay (R2 not met is a failed run, not a measurement);
   - `event "$run" trigger_entfernt "..."`, `note trigger_entfernt_s` (seconds from the end marker);
   - the consistency check with `excludeTargetWrites=true` and `targetSnapshot=<id>`, and `tgt_fk_violations` in the same snapshot (or in the check of the service, if it counts them already);
   - then `COMMIT` in the exporting session and close it; also in `cleanup_run`, so that an abort does not leave it open;
   - grants for the role of the administration service: `USAGE` on `migration`, `SELECT` on `target_writes` (as in `findings.md`).
4. **Decided on 26.11.2026 and built (option 1): I0 to I3a export the snapshot inside the write freeze, before the router switch, and run the consistency check in it.** The handover as written: after the router switch the application writes to the target, and a consistency check that runs later sees those rows as deviations (3a has no `target_writes`). The same export, at the end of the drain and before the router switch, gives the checks exactly the migrated state; the source is frozen then, so it needs none. Not decided yet; it only matters once the scripts call the consistency check at all (`findings.md`: K1 and K2 not measured yet).
5. **Lab first**, then one I3b run at 1 GB on Azure, then the series.

**What not to change.** `umschalten_ende` and `lib/run-summary.py` (section 5); the counters of the consumer; the sequences ahead.

**For the thesis afterwards** (thesis repo, `CLAUDE.md`, open point "Snapshot"): mark it as solved, name the new event and the time the trigger drop takes in the evaluation of R2 and V2.
