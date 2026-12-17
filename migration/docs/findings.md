# Findings of the experiments

Status: **2026-11-27, the final (summative) series is complete**: all iterations with one version of this repository (`2f5a7fc`), 5 rounds at 1 GB and at 10 GB (I0 once per size), one abort run per iteration (B2), every requirement measured as chapters 3.3 and 4.2 define it (`lib/runfigures.py`, `docs/audit-against-thesis.md`). The results are in the next section; the series of 23. to 25.11.2026 further down are formative (an earlier version: the token of `az` in every call, no ongoing replication, no consistency check, no lag in time) and are kept for the diary.

This is working material for chapter 6 (evaluation) and for the diary, not text of the thesis. The requirement numbers are those of chapter 4 (V1 to V3 availability, K1 to K5 consistency, P1 and P2 performance, B1 to B3 operation, R1 to R3 constraints).

## Final series (26. to 27.11.2026)

**Setup.** As in the formative series (below), with: warm-up 120 s (not recorded), 120 s of load before the migration, **120 s of ongoing replication** after the copy, 120 s of load after the switch, the consistency check after the load (in a snapshot of the target from the end of the migration), the probe of the lag every second, the WAL of the slot every second. Data: 1 GB = 1000 users (1.48 GB on disk), 10 GB = 7000 users (10.2 GB). PostgreSQL 18.6 on both sides. Results in `results/final/` (gitignored): `analysis-1gb.md`, `analysis-10gb.md` and the CSVs, regenerate with `lib/analyse-series.py --results results/final --size 10gb --compare-size 1gb`. One run (I1, round 5, 10 GB) ended before its migration because the computer that steers the runs lost its connection (an update of its router); the round was resumed (`--first-round 5`), the run is not in the results.

**Requirements** (met when the criterion holds in all runs; m of n runs):

| Iteration | V1 | V2 | V3 | K1–K5 | P1 | P2 | B1 | B2 | B3 | R2 | R3 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore (status quo) | not met (+747 s) | not met (132 s at 1 GB, 879 s at 10 GB) | met | met (1/1 per size) | - | - | - | - | met | - | met |
| I1 logical replication | **not met** (+8.5 s) | met | met | met (10/10) | **not met at 10 GB (2/5)**, met at 1 GB | met | met | met | met | - | met |
| I2 Debezium and JDBC sink | met (+1.6 s) | **not met at 10 GB (4/5**, one run 32.0 s), met at 1 GB | met | met (10/10) | met | met | met | met | met | - | met |
| I3a own consumer, write freeze | met (+0.8 s) | met | met | met (10/10) | met | met | met | met | met | - | met |
| I3b own consumer, no write freeze | met (0 s) | met | met | met (10/10) | met | met | met | met | met | met (10/10) | met |

**Downtime** (sum of the windows of failed writes, median (minimum to maximum) over 5 runs):

| Iteration | 1 GB (s) | 10 GB (s) | Copy at 10 GB (s) | Catch-up after the freeze (s) |
| --- | --- | --- | --- | --- |
| I0 | 131.5 | 878.8 | 874 | - |
| I1 | 4.9 (4.3 to 7.7) | 13.4 (10.7 to 15.0) | 393 (305 to 411) | 2.5 |
| I2 | 26.5 (24.5 to 29.6) | 28.1 (24.6 to 32.0) | 793 (744 to 823) | 22.9 (19.2 to 26.8) |
| I3a | 7.8 (7.5 to 8.1) | 8.6 (8.2 to 9.3) | 820 (728 to 857) | 4.2 |
| I3b | 0 | 0 | 831 (813 to 908) | 4.2 (after the flip, not seen by the clients) |

**What the final series shows:**

- **K1 to K5 hold in every run of every iteration** (42 runs with a consistency check, all `ok`): no missing, additional or different row, no checksum difference, no foreign key violation, no sequence behind, every acknowledged write found exactly once. For I3b the check leaves out the rows the application wrote on the target after the flip (55 to 124 keys per run).
- **V1:** I2, I3a and I3b keep the downtime independent of the size. **I1 does not, and not because of the replication:** its catch-up after the freeze is 2.5 s at both sizes, but the row counts of both sides inside the freeze take 4 to 8 s at 10 GB (under 1 s at 1 GB; 1 to 2 s at 10 GB in I2 and I3a, probably because in I1 the target reads rows that the copy has just written, not verified). The counts are a check of the procedure that is now also done by the consistency check after the switch, so this time is avoidable (a design recommendation).
- **V2:** I2 lies at the limit (24.6 to 32.0 s at 10 GB): its catch-up waits for Debezium's commit of its offsets (up to 10 s) and the sink.
- **P1:** I1 raises the p95 of the requests during the copy by more than 20 % in 3 of 5 runs at 10 GB (median ratio 1.24, mainly the writes: 26.8 against 20.8 ms); the throughput stays at 20 requests per second everywhere. Caveat: at 10 GB the p95 of the phase before is about 16 ms against 9 ms in the ongoing replication, so even after the warm-up of 120 s the baseline of P1 seems inflated after a seed of 10 GB (cold caches; at 1 GB the phases are equal); P1 is therefore rather too lenient at 10 GB.
- **P2:** after the copy the lag falls below 5 s within 1 s in every run and stays there (at most 1.2 s in the ongoing replication); during the copy it is large for I2 and I3 (600 to 800 s at 10 GB: the snapshot first, then the backlog), small for I1 (2 to 23 s).
- **B1:** the most WAL held back is 3.9 % of the free storage at the start (I2 at 10 GB), far below 10 %.
- **B2:** the abort after the ongoing replication leaves no failed write and no slot in all four iterations; every acknowledged write is in the source.
- **R2 (I3b):** the triggers are dropped in the first attempt in every run, 159 to 179 ms in the database, 1 s after the end marker.
- **The seed** of 10 GB took 4 to 50 minutes (not part of a run, so no effect on the measured values); the cause is not found (see the open points).

## Formative series (23. to 25.11.2026)

An earlier version of the scripts (see the status above); kept for the diary and the formative evaluation of chapter 5.

### Setup

- **Data:** 10 GB = 7000 users with 50 messages each (about 1.5 million rows, most bytes in the attachments); the same data set in every run (data seed 1); 1 GB = 1000 users (1.48 GB on disk after the seed).
- **Load:** 20 requests per second through the migration router, 120 s before the migration starts and 120 s after the switch. The load seed is the number of the round (1 to 5); the iterations of a round run under the same workload and alternate in order from round to round.
- **Servers:** PostgreSQL 18.6, General Purpose `Standard_D2ds_v5` (2 vCores), 128 GiB (P10), source and target in `germanywestcentral`, peered; the target AKS cluster hosts Kafka Connect and the consumer; Kafka is a Confluent Cloud Basic cluster.
- **Measured by the clients,** not by the scripts: the downtime is the span from the first to the last failed write in `anfragen.csv` (every failure was a `503` of the write freeze); the check of the acknowledged writes (K3) looks every acknowledged write up in the target.

### Results of the series at 10 GB

Median (minimum to maximum) over 5 runs. Generated by `lib/analyse-series.py`.

| Iteration | Copy time (s) | Downtime (s) | Failed writes |
| --- | --- | --- | --- |
| I0 dump and restore | 871 (866 to 877) | 876 (870 to 882) | 4367 (4224 to 4453) |
| I1 logical replication | 407 (372 to 448) | 14.5 (12.2 to 16.5) | 72 (64 to 85) |
| I2 Debezium, JDBC sink | 767 (753 to 783) | 31.2 (23.9 to 34.7) | 145 (114 to 180) |
| I3a own consumer, write freeze | 790 (724 to 907) | 10.4 (9.5 to 11.0) | 51 (49 to 69) |
| I3b own consumer, no write freeze | 755 (750 to 828) | 0 | 0 |

- **K3 (no lost or duplicated writes):** in every run of every iteration all acknowledged writes were found, none missing, duplicated or different (I0 3,623, I1 8,902, I2 14,668, I3a 15,151, I3b 15,271 acknowledged writes in total).
- **Reads (V3):** no read failed in any run (100 % of the reads succeeded), also while the writes were frozen.
- **K4 (foreign keys):** 0 violations at the end in every run that measures it (I3a and I3b), and **in the middle of the stream** as well (0 in all 10 runs of iteration 3); I0 to I2 cannot measure the middle, see below.

### What each iteration showed

**I0, dump and restore.** The downtime is the copy: 14.6 minutes at 10 GB, and it grows with the size of the database. This is the baseline against which V1 and V2 are judged. With 20 requests per second about 4,400 writes failed per run.

**I1, native logical replication.** The downtime is only the catch-up of the last changes plus the copy of the sequences (12 to 17 s), independent of the copy (407 s). What the thesis can point to:

- Logical replication does not carry sequences; they are copied at the write freeze (K5).
- A replication connection cannot sign in with a Microsoft Entra token, so the target connects to the source as a native role (`migration_repl`) with a password from the Key Vault: the one password in the environment (R1).
- The replication over the network can break: once in 9 runs (round 5) the worker lost its connection (`SSL error: unexpected eof`) and was back after 2 s. The script survives this and notes it; the run was repeated and is not in the table.
- The slot holds WAL back on the source: median 441 MiB, at most 509 MiB (B1).

**I2, Debezium, Kafka and the JDBC sink.** The downtime is about twice that of I1 (24 to 35 s). Kafka Connect commits its offsets only every 10 s, and the script has to wait for the commit of the final position of the source before it may cut over; this share cannot be shortened by the script. The finding with the larger weight is about consistency:

- The sink writes every table on its own, so a child row can arrive before its parent. In the lab the foreign keys are switched off for the connection with `session_replication_role = replica`. **The managed server does not allow it** (`GRANT SET ON PARAMETER` and `ALTER ROLE ... SET` are refused; members of `azure_pg_admin` can set it, but not as a startup option, and the Debezium sink cannot run a statement after it connects; PostgreSQL 18.6, 2026-11-24).
- The script therefore drops the foreign keys of the (empty) target for the copy, adds them back as `NOT VALID` inside the write freeze and validates them after the switch (1 to 2 s). Until then **the foreign keys of the migrated rows are not proven, and the target is in a state that never existed on the source.** K4 can only be measured at the end for I0 to I2. R2 (schema unchanged) is kept for the result, not for the way there.
- The slot holds WAL back until Connect commits: median 31 MiB, but two of five runs held back 5.4 GiB (B1).

**I3a, own consumer with a write freeze.** The consumer applies whole transactions of the source in the order of their commits, checks the foreign keys, and stores its position in the same transaction of the target. After the start marker (the snapshot is loaded and the stream has caught up) it is strict: an error stops the consumer, nothing is skipped silently. Findings:

- The downtime is 9.5 to 11.0 s in all 5 runs (median 10.4 s), a third of I2 (31 s): the end of the stream is known from an end marker that the script inserts, not from the commit of the offsets of Kafka Connect, so the 10 s flush is no part of it. The remaining downtime is the wait for the write transactions in flight, the end marker (5.3 to 5.6 s from the freeze to the applied marker, in every run) and the switch of the router (the source has to refuse writes until the clients are on the target).
- K4 is 0 **in the middle of the stream and at the end** in all 5 runs; no events were skipped before the start marker (tolerant mode was not needed).
- The snapshot of the tables with a **foreign key to themselves** (replies to messages, parent folders) was slow because of the order of the rows. A first series at 10 GB on the morning of 25.11.2026 was run with a workaround (the self references dropped for the copy, `DROP_SELF_FKS=1`); the consumer then got the fix (rows ordered in memory, consumer PR #3) and the series in the table runs **without any workaround**. The first series stays in `results/` and is replaced in the analysis by the later runs of the same rounds.
- The slot holds WAL back during the snapshot, between 17 MiB and 5.6 GiB depending on the run (median 714 MiB; per run 99, 714, 2,697, 5,576 and 17 MiB). The slot is confirmed when Connect commits its offsets; why the same procedure holds back 17 MiB in one run and 5.6 GiB in another is not explained. Against 128 GiB of storage this is no problem here, against a small server it would be (B1).

**I3b, own consumer without a write freeze.** The router flips while both sides are written; the application's rows on the target win (`target_writes`, sequences of the target 1,000,000 ahead of the source), the source is frozen only after the flip, and the consumer applies the late transactions. Series of 5 at 10 GB:

- **No downtime:** no write and no read failed in any of the 5 runs (**0 failed writes**), and all 15,271 acknowledged writes were found. K4 is 0 in the middle and at the end, the counters of the mailboxes are 0 off on both sides, the lag of the consumer at the flip was 0 ms in every run.
- **Time:** the end marker was applied 5.3 to 5.6 s after the freeze of the source, the same as in I3a, but the clients do not see it, because the router had switched before. The copy took 750 to 828 s (median 755 s), like I3a.
- **What the application wrote on the target:** 100 to 137 rows per run (615 in total) are in `target_writes` at the end of the drain, written between the installation of the triggers and the end of the stream.
- **0 events skipped** in all 5 runs: the paths "target wins" and "violation" did not occur, because the switch of the router takes only 3.3 to 3.9 s (the source is still written during that time), the source is frozen 0.2 s after the router answers from the target, and the rate is 20 requests per second. **The experiment therefore shows that the cutover is safe when nothing overlaps, not that the rule for an overlap is right;** that rule is covered only by the unit and integration tests of the consumer. An experiment with overlapping writes (a higher rate, or writes to the same rows on purpose) is open.
- The target has rows that the source does not have (written after the flip), so the row counts are recorded, not compared; the consistency check that leaves out the keys of `target_writes` is prepared (see the end).

**I3b with the end of the cutover at the drain (decision C1, first run on 26.11.2026, 1 GB, one run).** Since C1 the triggers are dropped right after the end marker has been applied, and the checks read a snapshot of the target exported just before the drop (`docs/i3-design.md`, section 4.2). The series above measured the earlier behaviour (triggers until the cleanup), so 3b needs a new series. The first run (`results/20261126T002010Z-i3b-eaa2e218-...`):

- **End of the cutover:** the triggers were dropped in the first attempt (no lock timeout), event `trigger_entfernt` **3.7 s after `lag_null`** (times of the administration service). Most of that is the script: the export, the query of the triggers and the drop are three psql connections, each with an Entra token from `az`. The duration of the `DROP TRIGGER` statements alone is not measured.
- **K1 and K2 for the first time on Azure:** the consistency check of the administration service with `excludeTargetWrites` and `targetSnapshot` found all 8 tables `ok` (72 s at 1 GB), leaving out the 78 keys of `target_writes` (17 mailboxes, 26 messages, 35 recipients).
- Otherwise as in the series: 0 failed requests (11,098), K3 1,618 of 1,618, K4 0 in the middle and at the end, the counters 0 off on both sides, 0 events skipped, the copy 123 s, the end marker applied 5.5 s after the freeze of the source.

### What the formative findings said about the requirements

| Requirement | State |
| --- | --- |
| V1 downtime independent of the size | **Not measured.** The series are at 10 GB only. I0 grows with the size; to show that the others do not, a series at 1 GB is missing (about 10 minutes per run, 4 h for 5 iterations x 5 rounds). |
| V2 limit of the downtime (30 s proposed) | I1 (14.5 s), I3a (10.4 s) and I3b (0 s) meet it in every run; I2 misses it in 3 of 5 runs (median 31.2 s, 23.9 to 34.7 s), I0 by far. |
| V3 reads available (99.9 %) | 100 % in all runs. |
| K1, K2 completeness and content | The scripts compare the row counts of both sides in every iteration. The checksums per table and the primary keys (K1, K2) are done by the consistency check of the administration service (`POST /consistency-checks`), which only the script of I3b calls (since 26.11.2026, in the snapshot of the end of the drain; `ok` in the first run at 1 GB). For I0 to I3a the check is built in the same way (a snapshot exported before the router switch), not run yet; in the series of 25.11.2026 K1 and K2 on Azure rest on the row counts and on K3 (every acknowledged write has its content in the target). |
| K3 no lost or duplicated writes | Met in all runs. |
| K4 foreign keys and transaction boundaries | 0 at the end everywhere; measured in the middle of the stream only for I3a and I3b (0 in all 10 runs); I2 has a window with unproven foreign keys. |
| K5 sequences | No key collision after the switch in any run (no failed write after the switch). I1 to I3a copy the values, I3b sets them ahead of the source (+1,000,000); no key collision in any run. |
| P1 effect on the application | Response times and throughput by phase are in `lib/analyse-series.py` (the table "What the application sees"). The throughput stays at 20 requests per second in all iterations except I0 (15 while the writes are frozen). The write p95 after the switch of I1 (median 149 ms against 43 ms before) is not explained yet. |
| P2 lag converges | The lag of the slot (`lag_bytes`) is no lag measure for I2 and I3 (the slot is confirmed when Connect commits); I3 has the lag of the consumer in `replikation.csv`. |
| B1 WAL on the source | I1 at most 0.5 GiB; I2, I3a and I3b between 11 MiB and 5.6 GiB during the copy, depending on the run (not explained). Compare with the threshold of chapter 4. |
| B2 rollback | **Not tested.** Every script removes its replication when it fails, and the source stays the leader until the switch; an abort run (`abbruch`) as a measurement has not been done. |
| B3 observability | `replikation.csv` and `ereignisse.csv` are complete in every run; the consumer has a status endpoint and counters. |
| R1 managed service without superuser | The findings of I1 (password of the replication role, drop of the slot only as that role) and I2 (no `session_replication_role`) are the main results of this requirement. I3 needs none of these workarounds (no `session_replication_role`). |
| R2 schema unchanged | Kept; I2 changes the foreign keys during the copy and restores them. I3b adds triggers and the schema `migration` to the target during the run and removes them. |

## Limits of the measurements

- **One workload:** 20 requests per second, one data set, one server size; at a higher load or with overlapping writes I3b's skipped events and the lost updates of the counters would show up (they did not in 5 runs), and the lag after the copy could behave differently.
- **Five runs per iteration:** enough to show the spread (the downtime of I3a is 9.5 to 11.0 s, the one of I2 23.9 to 34.7 s), too few for statistics beyond median, minimum and maximum.
- **Different versions of the scripts:** I0 and I1 were run with an earlier version of the scripts than I3; the table `Runs and versions` of the analysis script lists the version of every series. A run that was repeated after a fix replaces the earlier one; the earlier ones stay in `results/`.
- **The environment drifted during the series.** The seed of the source took between 4.2 and 42.5 minutes for the same 10 GB (in the order of the runs of the last series: 4.5, 14.2, 4.7, 7.0, 4.2, 42.5, 15.7, 15.8, 42.5, 38.9 min), without a relation to the iteration. The copy time falls with the round in both iterations (I3a 907, 826, 790, 749, 724 s; I3b 828, 826, 753, 755, 750 s). A cause on the Azure side is possible (the disks are P10 with burst credits for the IOPS), **but no disk metrics were looked at, so it is not verified**. The comparison within a round is hardly affected (the iterations of a round run one after the other and alternate in order); the **copy times of I3 against those of I0 to I2 (other days) are not comparable with any confidence**, the downtimes are less affected because they do not depend on the copy.
- **The scripts asked `az` for an Entra token for every database call** (about 0.7 s each; 860 ms per call against 180 ms with the token at hand, measured on 26.11.2026), several of them inside the write freeze (the drain, the end marker, the sequences, the row counts). The downtimes of the series up to 26.11.2026 contain that time. Since then the scripts keep the token (`pg_token_refresh` before the freeze); a call still opens its own connection (about 0.18 s, an open session would take 0.03 s).
- **The downtime of the clients includes the router:** it contains the time that the router needs to answer from the other side (nginx reload).
- **One region, one cloud, one managed service:** the findings about `session_replication_role` and the replication role belong to Azure Database for PostgreSQL Flexible Server 18.6 as of 2026-11-24.

## Open

After the final series (27.11.2026): the spread of the seed time at 10 GB (4 to 50 minutes) is not explained (in the lab a seed of 3000 users was 45 % slower without autovacuum, growing linearly, which does not explain it; `run-series.sh` now waits up to 2 hours, #37); the row counts inside the freeze (I1, V1) could move out of the freeze. The points below are from the formative series; 1 to 4 are done by the final series.

1. A series at 1 GB for V1 (all iterations).
2. K1 and K2 with the consistency check of the administration service after every run (checksums and keys per table), if the thesis wants to claim them. I3b does it since 26.11.2026 (see 4). For I0 to I3a decided on 26.11.2026 (pull request open): the scripts export a snapshot of the target inside the write freeze, before the router switch, and run the check in it. The series of 25.11.2026 have no consistency check, so K1 and K2 for I0 to I3a come with new runs (the series at 1 GB, point 1, is the natural place). The check reads both databases completely: expect minutes at 10 GB.
3. B2: one abort run per iteration.
4. The consistency check between source and target that leaves out the keys in `target_writes` (`excludeTargetWrites`; lib-api-contracts and service-administration, pull requests prepared). Merged on 25.11.2026. Since 26.11.2026 (decision C1) the script of I3b calls it on the target in the snapshot exported at the end of the drain (`targetSnapshot`; lib-api-contracts v0.3.0, service-administration #7, tool-migration #29) and grants the role of the administration service `USAGE` on the schema `migration` and `SELECT` on the table. First run on Azure on 26.11.2026: `ok`. **Open: a new series of I3b** (the series of 25.11.2026 ran with the triggers until the cleanup).
5. The explanation of the write p95 after the switch of I1.
6. An I3b experiment with overlapping writes (higher rate, or writes to the same rows on both sides on purpose), to exercise the rule "the target wins" and the counting of the skipped events.
7. The disk metrics of the servers (IOPS, burst credits) for the days of the series, to check the drift of the seed and copy times; and the cause of the very different WAL retention between runs.
