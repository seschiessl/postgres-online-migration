# tool-migration

The procedures of the migration experiments of the thesis *Unterbrechungsfreie Live-Migration von PostgreSQL-Datenbanken*: one script per iteration, one runner that puts a load through the [migration router](/infrastructure/argocd#the-migration-router), runs the migration in the middle of it and collects the results.

| Iteration | Script | State |
| --- | --- | --- |
| I0 dump and restore (offline) | `i0-dump-restore.sh` | series of 5 at 10 GB done (2026-11-23) |
| I1 native logical replication | `i1-logical-replication.sh` | series of 5 at 10 GB done (2026-11-24) |
| I2 Debezium, Kafka, JDBC sink | `i2-debezium-jdbc-sink.sh` | series of 5 at 10 GB done (2026-11-25) |
| I3a Debezium, own consumer, write freeze | `i3a-debezium-consumer.sh` | series of 5 at 10 GB done (2026-11-25), repeated without the workaround for the self references |
| I3b Debezium, own consumer, no write freeze | `i3b-debezium-consumer.sh` | smoke test at 1 GB passed (2026-11-25), series at 10 GB running |

The results so far and what they say about the requirements: [docs/findings.md](docs/findings.md).

## How a run works

```
run-experiment.sh i0 --rate 20 --before 120 --after 120
```

1. A **load run** starts in the administration service, aimed at the router (`http://migration-router.migration-router.svc/api/v1`), which answers from the source.
2. After `--before` seconds the script of the iteration runs with the id of the load run. It puts the phases into the `events.csv` of the run (`schreibstopp`, `anfangskopie_start`, `anfangskopie_ende`, `lag_null`, `umschalten_start`, `umschalten_ende`) and flips the router.
3. After `--after` more seconds the load stops, **every acknowledged write is checked in the target** (K3), and `anfragen.csv`, `ereignisse.csv`, the summary and the verification are saved in `results/<time>-<iteration>-<run>/` (not in git).

The downtime is what the load generator sees: the requests that failed (`503` of the write freeze) in `anfragen.csv`.

**What every run measures for the thesis (since 26.11.2026, `lib/measure.sh`, `docs/audit-against-thesis.md`):**

- **Phases:** before (load from `lauf_start`, after a warm-up of `WARMUP_SECONDS`, default 120 s, that is not recorded), copy (`anfangskopie_start` to `anfangskopie_ende`), **ongoing replication** (`HOLD_SECONDS`, default 120 s, of steady replication under load before the freeze, the flip in I3b), switch, operation on the target (`umschalten_ende` plus `--after` seconds; it ends with `lauf_ende`).
- **The consistency check after the load:** the script of the iteration tells `run-experiment.sh` when the migration is done; the load runs `--after` seconds and stops, and only then the script runs the consistency check. Otherwise the check (it reads both databases completely) is measured as operation on the target (write p95 796 ms during the check against 18 ms outside it in the run of 26.11.2026).
- **The lag in time, the same for I1 to I3 (P2, B3):** a probe row in `migration.marker` of the source every second, from the start of the copy to the freeze (I3: from the start marker; I3b: to the flip). The subscription, the JDBC sink (`collection.name.format` `${source.schema}.${source.table}`) and the consumer carry it into `migration.marker` of the target, where `arrived_at` (default `clock_timestamp()`) records its arrival: `verzoegerung.csv` of the run, one line per row (`verzoegerung_ms` = arrival − creation, two server clocks).
- **The WAL held back every second (B1, B3):** `wal.csv` of the run (`lag_bytes`, `zurueckgehalten_bytes` of the slot), from the start of the copy to the cleanup. `replikation.csv` stays, with what each iteration has on top (tables ready, sink lag, the counters of the consumer).
- **The setup of the run:** `lauf.json` with the commit of this repository, the images of the deployments of both clusters, the PostgreSQL versions, the size of both databases and the free storage of the source at the start (Azure metric `storage_free`, B1).
- **Abort runs (B2):** `run-experiment.sh … --abort-at after_hold` (or `run-series.sh --abort-at after_hold`) ends I1 to I3 after the ongoing replication, before the freeze: event `abbruch`, everything of the run is removed, the source stays leading, the load runs on, K3 is checked in the source, `slots_nach_abbruch` in `zusatz.csv`. Every script also lifts the freeze when it ends after the freeze and before the switch, and `run-experiment.sh` keeps the files of the load run of a run that failed.
- **I0 once per size:** `run-series.sh --i0-rounds 1`.

**K1 and K2 in every iteration (since 26.11.2026):** the script of the iteration exports a snapshot of the target at the end of the migration (`lib/checks.sh`, `snapshot_export`) and, once the router points to the target, runs the consistency check of the administration service in it (`targetSnapshot`): checksums and keys per table, the foreign keys (K4) and the sequences (K5), in `konsistenz.csv` of the run, with `konsistenz_ergebnis` and `konsistenz_s` in `zusatz.csv`. In I0 to I3a the export is inside the write freeze, after the drain and the row counts and before the router switch; the session is opened before the freeze, so only the export itself (milliseconds) is downtime. The source is frozen and needs no snapshot. In I3b the export is the end of the cutover (see there). Without the snapshot the check would see what the application writes to the target after the switch as deviations. `CONSISTENCY_CHECK=0` skips it, `CHECK_TIMEOUT` (3600 s) bounds it; it reads both databases completely (72 s at 1 GB, minutes at 10 GB) and runs after the cleanup of the replication where the check does not need it (I1, I2), before it in I3 (the consumer stays until then). A check that fails ends the run, one that finds deviations is a result. The administration service has to know `targetSnapshot` (lib-api-contracts v0.3.0); the script stops if the service does not echo it.

## I0: dump and restore

The writes of the source are frozen (`PUT /ops/write-freeze`), then a Job in the **TARGET cluster** (`migration-jobs`) runs `pg_dump | pg_restore` between the two servers over the peering, so that the data does not pass through the Mac. The copy is *data only* into the schema that Flyway has created in the target (owners and grants stay the ones of Terraform), in one transaction, the values of the sequences included. Then the row counts of both sides are compared, and the router is switched. The source stays frozen, so that no write can reach it by mistake.

Before anything is frozen the script checks: the router points to the source, both schemas have the same Flyway version, the target is empty, and the role has the rights to write.

## I1: native logical replication

A publication on the source (created by the administrators group as the owner of the tables) and a subscription on the target copy the data while the source keeps taking writes. When all tables are copied and the lag is below 256 kB, the writes are frozen, the script waits until the target has the last position of the source (`confirmed_flush_lsn` of the slot), copies the values of the sequences (logical replication does not carry them), compares the row counts, switches the router and removes subscription, slot and publication. The downtime is the catch-up of the last changes, not the copy. The lag and the WAL that the slot holds back (requirement B1) are written every 10 seconds to `replikation.csv` of the run. If the script fails, the replication is removed again (a slot that nobody reads holds the WAL of the source back until the disk is full); the source stays frozen if it was.

The target server connects to the source as the **native role `migration_repl`**: a replication connection cannot sign in with a Microsoft Entra token (a normal connection with the token works, `replication=database` is refused), so this is the one password in the environment. It is generated by Terraform and is a secret of the Key Vault of PROTO SOURCE, which the script reads with `az keyvault secret show` (you are *Key Vault Secrets Officer*).

## Series for the evaluation

```
run-series.sh --iterations "i0 i1" --runs 5 --size 10gb
```

Every iteration N times, each run on a **fresh, identical data set**: before every run the router goes back to the source, the writes are unfrozen, both databases are reset and the source is seeded again (same profile and data seed, so the data is the same in every run). The load generator gets the number of the round as its seed (which users and operations, in which order), the same for all iterations of a round, so the workload varies between the rounds while the iterations of a round are compared under the same workload (`--fixed-load-seed` keeps seed 1; `--data-seed` changes the data). The iterations alternate in order from round to round (`i0 i1`, `i1 i0`, ...), so that a drift of the environment does not always hit the same one. It stops at the first error and leaves everything as it is. To repeat one run of a series that failed, start it at its round: `run-series.sh --iterations i1 --runs 1 --first-round 5` (load seed 5, the order of the round follows its number).

A lost connection of the replication is not an error of the run: the worker of the subscription starts again by itself, the script notes `replikationsfehler` in `zusatz.csv` of the run (column `replication_errors` of `summary.csv`) and carries on. It stops when new errors come in three polls in a row (`ERROR_POLLS_LIMIT`), which is a worker that does not recover. This happened once in 9 runs of I1 (round 5, `SSL error: unexpected eof while reading` in the log of the target, the worker was back after 2 s), and it is a property of the replication over the network that belongs in the evaluation, not a failure to hide.

Results go to `results/series-<time>/` (gitignored): `summary.csv` with one line per run (copy time, freeze to switch, first to last failed write as the clients saw it, failed requests, the check of the acknowledged writes, the lag and the WAL that the slot holds back, the errors of the replication that the run survived), `meta.txt` (what was run, version of this repository, size of the servers), `series.log` and the directories of the runs. A 10 GB run takes about 20 to 40 minutes with the seed, so 5 rounds of two iterations are 4 to 6 hours. The servers cost about 0.46 USD per hour in that time (General Purpose D2ds_v5 each, see tf-az-proto-source).

### Evaluating a series

```
RESULTS_DIR=results lib/analyse-series.py --size 10gb --compare-size 1gb --runs-csv runs.csv --stats-csv stats.csv
```

Finds the runs through `results/series-*/summary.csv` and `meta.txt` and computes every figure from the run directory itself (`lib/runfigures.py`, the definitions of chapter 3.3 and the criteria of chapter 4.2 of the thesis; `run-summary.py` writes the same figures as one line of `summary.csv`). It prints Markdown tables per iteration: **the requirements, each "met (m/n)" over the runs** (a requirement is met when its criterion holds in all runs), V1 against the series of `--compare-size`, the downtime as the sum of the windows of failed writes (and the span for comparison, failed writes outside the switch), the consistency check (K1, K2, K4, K5) and K3, the lag in time from the probe and the WAL held back (also as a share of the free storage at the start), response times (p50, p95, p99) and throughput per phase (before, copy, ongoing replication, switch, after) with the ratios of P1, what the cutover of iteration 3 costs, and the abort runs (B2) on their own. `--runs-csv` writes one line per run, `--stats-csv` one line per iteration and metric (n, median, minimum, maximum and the quartiles q1 and q3, inclusive method), `--box-csv FILE --metric NAME` one line per iteration of one metric (default: the downtime) in the form of a box plot, for pgfplots or a spreadsheet. When a round was repeated after a fix, the latest run counts (`--all` keeps every run, `--series NAME ...` takes only the named series); the first table lists the series and versions behind every iteration. Python 3, standard library only.

A box plot of the downtime with pgfplots (**not compiled**: pgfplots is not in the TeX installation of the Mac, and the thesis does not load it yet; it follows the pattern of the pgfplots manual for `boxplot prepared`):

```latex
% analyse-series.py --box-csv downtime.csv  (columns index, label, min, q1, median, q3, max)
\pgfplotstableread[col sep=comma]{downtime.csv}\downtime
\begin{tikzpicture}
  \begin{axis}[boxplot/draw direction=y, ylabel={Downtime (s)}, ymode=log,
                xtick={0,...,4}, xticklabels={I0,I1,I2,I3a,I3b}]
    \pgfplotsinvokeforeach{0,...,4}{
      \pgfplotstablegetelem{#1}{min}\of\downtime    \edef\lw{\pgfplotsretval}
      \pgfplotstablegetelem{#1}{q1}\of\downtime     \edef\lq{\pgfplotsretval}
      \pgfplotstablegetelem{#1}{median}\of\downtime \edef\md{\pgfplotsretval}
      \pgfplotstablegetelem{#1}{q3}\of\downtime     \edef\uq{\pgfplotsretval}
      \pgfplotstablegetelem{#1}{max}\of\downtime    \edef\uw{\pgfplotsretval}
      \addplot+[boxplot prepared={draw position=#1, lower whisker=\lw, lower quartile=\lq, median=\md,
                                  upper quartile=\uq, upper whisker=\uw}] coordinates {};
    }
  \end{axis}
\end{tikzpicture}
```

A log axis does not take a downtime of 0 (I3b has none): leave `ymode=log` out or plot I3b separately. With 5 runs the whiskers are the minimum and the maximum.

## I2: Debezium, Kafka and the JDBC sink

Like I1 the source takes writes during the copy. A publication on the source (created by the administrators as the owner of the tables), then Kafka Connect in the TARGET cluster (scaled from 0 to 1 for the run) with two connectors: the **Debezium source connector** (snapshot, then the changes, as `migration_repl`, one topic per table in Confluent Cloud) and the **Debezium JDBC sink** (writes to the target with the workload identity of the pod). The writes are frozen when the snapshot is read and the sink has less than 200 records to read; then the script waits until Debezium has confirmed the final position of the source (Kafka Connect commits its offsets every 10 s, so this is the part of the downtime that this iteration cannot shorten) and the sink has read everything, copies the sequences, compares the row counts, switches the router and removes the run (connectors, slot, publication, topics, Kafka Connect back to 0).

What sets it apart from I1 (the evaluation is about this): the sink writes every table on its own, so a row can arrive before its parent and the foreign keys cannot be checked while it writes. In the lab and in native replication this is solved with `session_replication_role = replica`; the managed server does not let the sink have it: `GRANT SET ON PARAMETER` and `ALTER ROLE ... SET` are refused, only members of `azure_pg_admin` can set it, and even they cannot as a startup option (`options=-c ...` in the JDBC URL fails with `permission denied to set parameter`), while the Debezium sink cannot run a statement after it connects (tested on PostgreSQL 18.6, 2026-11-24). The script therefore **drops the foreign keys of the target for the copy** (the target is empty), adds them back as `NOT VALID` inside the write freeze (instant, they are checked for new rows) and **validates them after the switch** (its duration is `fk_validation_s` in `summary.csv`, noted in `zusatz.csv`): until then the foreign keys of the migrated rows are not proven. The state in between is not a committed state of the source.

## I3a: Debezium, Kafka and the own consumer, with a write freeze

`run-experiment.sh i3a` (or `i3a` in `run-series.sh --iterations`), `i3a-debezium-consumer.sh` (a thin wrapper: both variants are `i3-debezium-consumer.sh`). Design: [docs/i3-design.md](docs/i3-design.md), the consumer: [service-migration-consumer](/consumer).

The source gets a marker table (`migration.marker`, created by the administrators as the owner of the tables) and the publication; Kafka Connect runs the Debezium source connector (with transaction metadata, notifications and a heartbeat that writes a marker every 10 s), the consumer in the TARGET cluster loads the snapshot in the order of the foreign keys and then applies **whole transactions of the source in the order of their commits**, with the foreign keys checked and without `session_replication_role`. The script inserts the **start marker** as soon as the consumer has its first row of the snapshot (from that marker on the consumer is strict, before it tolerant), waits for a lag of the consumer below `LAG_MS` (2 s), freezes the writes, waits until the mailbox service has no write transaction open, inserts the **end marker** and waits until the consumer has applied it (everything committed before it is in the target). Then the sequences, the row counts, the router switch and the removal of everything of the run (connector, slot, publication, the schema `migration` on both sides, topics, the consumer and Connect scaled to 0).

What it measures differently from I2: the end of the stream is known from the end marker, not from Debezium's commit of its offsets (so `lag_null` does not include Kafka Connect's flush interval), and `replikation.csv` has the lag of the consumer (`consumer_lag_tx`, `consumer_lag_ms`, `marker_lag_ms`) and its counters (`uebersprungen_vor_start`, `konflikte_uebersprungen`). `lag_bytes` of the slot is not the replication lag here (the slot is confirmed when Connect commits its offsets); `zurueckgehalten_bytes` is the WAL that the source keeps (B1).

K4 is checked in the middle of the stream (after the start marker, the snapshot loaded and the lag small) and at the end: one transaction at `repeatable read` counts, for every foreign key of the target (built from `pg_constraint`), the rows without a parent. Both numbers are in `zusatz.csv` (`k4_fk_verletzungen_mitte`, `k4_fk_verletzungen_ende`) and in `summary.csv` (`k4_fk_mid`, `k4_fk_end`). `DROP_SELF_FKS=1` is for a consumer before the fix of 25.11.2026 and no longer needed.

## I3b: the cutover without a write freeze

`run-experiment.sh i3b`, `i3b-debezium-consumer.sh`. Everything is the same as in I3a up to the small lag. Then, instead of the write freeze (section 4.2 of the design):

1. The sequences of the target are set `SEQ_MARGIN` (1,000,000) ahead of the source, and a trigger on every table of the target (`i3b_target_writes`, function `migration.record_target_write`, created as the owner of the tables) writes `(table, key)` to `migration.target_writes` for every row that the application writes. It does nothing for the session user of the consumer.
2. `POST /target-leads` on the consumer: from the next boundary between two transactions it applies late transactions of the source as **TARGET_LEADS** (the target wins): an event of a row in `target_writes` is skipped and counted, one that violates a constraint is skipped and counted, the rest is applied.
3. The script waits for a lag below `FLIP_LAG_MS` (500) twice in a row, **switches the router** and then **freezes the source** (what still reaches it gets a 503), waits for the write transactions in flight, inserts the end marker and waits until the consumer has applied it.
4. **End of the cutover (decision C1).** A session of the administrators on the target opens `BEGIN ISOLATION LEVEL REPEATABLE READ`, exports a snapshot (`pg_export_snapshot()`) and stays open; then the triggers are dropped as the owner of the tables, each `DROP TRIGGER` in its own transaction with `lock_timeout` `TRIGGER_LOCK_TIMEOUT` (2 s), tried up to `TRIGGER_DROP_TRIES` (5) times. Triggers that stay fail the run (R2 not met). Event `trigger_entfernt` in `ereignisse.csv` (requires the administration service with lib-api-contracts v0.3.0), `trigger_entfernt_s` (seconds from the end marker, script overhead included), `trigger_drop_ms` (the drops measured in the database with `clock_timestamp()`, lock waits and timed out attempts included: the time in which they could hold writes of the application) and `trigger_drop_versuche` in `zusatz.csv`. `umschalten_ende` keeps its meaning (the router points to the target).
5. Checks, **on the target in the exported snapshot** (the application keeps writing there; what it writes after the export is not seen): foreign key violations of the target, and what the cutover costs, in `zusatz.csv` / `summary.csv`: events skipped (`konflikte_uebersprungen` / `skipped_target_writes`, `konflikte_verletzt` / `skipped_violations`, `uebersprungen_vor_start`), rows of `target_writes`, and the mailboxes whose counters (`message_count`, `unread_count`, `used_bytes`) are not what their messages add up to, on the source after the drain and on the target (`zaehler_abweichungen_*`; the difference is the lost updates of last-writer-wins), the lag at the flip, the row counts of both sides (the target has rows that the source does not have, so they are recorded, not compared).
6. K1 and K2 as in every iteration (see *How a run works*), here also with `excludeTargetWrites`: the script grants `ADMIN_TGT_PG_USER` (the role of the administration service of `ADMIN_URL` on the target) `USAGE` on `migration` and `SELECT` on `target_writes`, so that the check leaves out the rows that the application wrote on the target. Then the exporting session commits; on an abort the trap closes it.

The downtime of the clients is `first_to_last_failed_write_s` and `failed_writes`: there is no time from freeze to switch (the freeze comes after the flip). The K3 check of the acknowledged writes is unchanged and looks into the target.

## What it needs

- On the Mac: `az` (signed in, member of the groups below), `kubectl` with the contexts of both clusters (`aks-proto-source-gerwestce`, `aks-proto-target-gerwestce`), `psql`, `curl`, `jq`, on the tailnet. Bash 3.2 is enough.
- Entra groups that sign in to the servers (token of `az account get-access-token --resource-type oss-rdbms`, never written to a file or a command line): `PostgreSQL migration PROTO SOURCE` (read) and `PostgreSQL migration PROTO TARGET` (write), and for I1 the administrators groups of both servers (they create the publication and the subscription).
- The namespace `migration-jobs` in the TARGET cluster ([argocd-proto](/infrastructure/argocd)).

All addresses and names are variables with defaults in [`lib/common.sh`](lib/common.sh) and can be set in the environment.

## Reset between runs

The target has to be empty and the source has to be seeded and unfrozen. With the administration service (`POST /resets` with `RESET target`, `POST /seed-runs`), and the router back to the source:

```bash
kubectl --context aks-proto-source-gerwestce -n migration-router exec deploy/migration-router -- \
  sh -c 'cp /config/active-source.conf /tmp/active.conf && nginx -s reload'
```

The write freeze of the source is in the memory of the pod: restart `service-mailbox` in PROTO SOURCE, or `PUT /ops/write-freeze` with `{"enabled": false}`.
