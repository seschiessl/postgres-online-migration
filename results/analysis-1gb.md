## Runs and versions (1gb)

| Iteration | Runs | Load seeds | Series (version of tool-migration) | Data (GB) |
| --- | --- | --- | --- | --- |
| I0 dump and restore | 1 | 1 | series-20261126T034633Z (2f5a7fc) | 1.47 |
| I1 logical replication | 5 | 1,2,3,4,5 | series-20261126T034633Z (2f5a7fc) | 1.48 (1.47 to 1.48) |
| I2 Debezium and JDBC sink | 5 | 1,2,3,4,5 | series-20261126T034633Z (2f5a7fc) | 1.48 (1.47 to 1.48) |
| I3a own consumer, write freeze | 5 | 1,2,3,4,5 | series-20261126T034633Z (2f5a7fc) | 1.47 (1.47 to 1.48) |
| I3b own consumer, no write freeze | 5 | 1,2,3,4,5 | series-20261126T034633Z (2f5a7fc) | 1.47 (1.47 to 1.48) |

## Requirements (chapter 4.2)

Met when the criterion holds in all runs (m of n runs). "-": not measured by the runs or not applicable (I0 is the status quo; B2 comes from the abort runs, V1 from the comparison of two sizes).

| Iteration | V2 | V3 | K1 | K2 | K3 | K4 | K5 | P1 | P2 | B1 | B2 | B3 | R2 | R3 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | not met (0/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | - | - | - | - | met (1/1) | - | met (1/1) |
| I1 logical replication | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (1/1) | met (5/5) | - | met (5/5) |
| I2 Debezium and JDBC sink | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (1/1) | met (5/5) | - | met (5/5) |
| I3a own consumer, write freeze | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (1/1) | met (5/5) | - | met (5/5) |
| I3b own consumer, no write freeze | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (1/1) | met (5/5) | met (5/5) | met (5/5) |

## Downtime and switch (V2)

Downtime = sum of the windows in which writes fail (a window opens with a failed write and closes with the next successful one; a timeout of the client counts as failed). The span from the first to the last failed write for comparison. Failed writes outside the switch: before its start or after its end (± 2 s). Median (minimum to maximum).

| Iteration | Copy (s) | Ongoing replication (s) | Downtime (s) | Windows | First to last failed write (s) | Freeze to switch (s) | Switch (s) | Failed writes | Outside the switch | 503 / timeout / other |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 129.8 | - | 131.5 | 1 | 131.2 | 132.3 | 132.3 | 644 | 0 | 644 / 0 / 0 |
| I1 logical replication | 54 (43.3 to 54.7) | 125.4 (125.2 to 125.7) | 4.9 (4.3 to 7.7) | 1 | 4.3 (4.1 to 6.6) | 5.4 (5.1 to 7.6) | 5.4 (5.1 to 7.6) | 22 (21 to 40) | 0 | 127 / 0 / 0 |
| I2 Debezium and JDBC sink | 145.8 (145 to 154.3) | 133.3 (119.4 to 133.9) | 26.5 (24.5 to 29.6) | 1 | 26.1 (24.5 to 29.4) | 26.9 (25.4 to 30.1) | 26.9 (25.4 to 30.1) | 126 (114 to 158) | 0 | 673 / 0 / 0 |
| I3a own consumer, write freeze | 128.3 (117.2 to 128.7) | 124.3 (123.8 to 125) | 7.8 (7.5 to 8.1) | 1 | 7.5 (7.3 to 7.7) | 8.3 (8 to 8.6) | 8.3 (8 to 8.6) | 36 (32 to 51) | 0 | 190 / 0 / 0 |
| I3b own consumer, no write freeze | 127.5 (120.5 to 131.4) | 127.6 (126.2 to 129.6) | 0 | 0 | 0 | - | 8.8 (8.7 to 9) | 0 | 0 | 0 / 0 / 0 |

## Consistency (K1 to K5)

Consistency check of the administration service on the target in the snapshot exported at the end of the migration (I3b without the keys of target_writes). K3: every acknowledged write (created messages) looked up in the target. Sums over the runs; K4 mid and end the largest value of a run.

| Iteration | Check ok | Tables deviating | Row counts / missing / additional keys | Checksums different | FK violations | Sequences behind | Excluded keys | K3 acknowledged / found / missing / dup. / diff. | K4 mid / end (max) | Failed writes after the switch |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 1/1 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 1061 / 1061 / 0 / 0 / 0 | - / - | 0 |
| I1 logical replication | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 7400 / 7400 / 0 / 0 / 0 | - / - | 0 |
| I2 Debezium and JDBC sink | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 9484 / 9484 / 0 / 0 / 0 | - / - | 0 |
| I3a own consumer, write freeze | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 9213 / 9213 / 0 / 0 / 0 | 0 / 0 | 0 |
| I3b own consumer, no write freeze | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 415 | 9383 / 9383 / 0 / 0 / 0 | 0 / 0 | 0 |

## Lag and WAL (P2, B1, B3)

Lag in time from the probe (one row per second in migration.marker, arrival − creation): the largest value in the copy and in the ongoing replication, its p95 there, and after how many seconds of ongoing replication it was below 5 s for good. Catch-up: freeze to lag_null. WAL held back: the largest value of wal.csv, also as a share of the free storage of the source at the start. Gaps: the largest interval between two probes / two samples.

| Iteration | Lag max copy (s) | Lag max ongoing (s) | Lag p95 ongoing (s) | Below 5 s after (s) | Catch-up (s) | WAL held back (MiB) | of the free storage (%) | Gaps probe / WAL (s) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I1 logical replication | 0.7 (0.6 to 0.9) | 0.01 (0.01 to 0.21) | 0.00 (0.00 to 0.01) | 0.9 (0.5 to 1) | 2.5 | 5 (4 to 5) | 0.00 (0.00 to 0.01) | 1 / 1 |
| I2 Debezium and JDBC sink | 80.0 (67.2 to 80.6) | 0.99 (0.78 to 1.00) | 0.80 (0.73 to 0.90) | 0.1 (0 to 1) | 22.6 (21.4 to 26.3) | 10 (6 to 11) | 0.01 (0.01 to 0.01) | 1 / 1 |
| I3a own consumer, write freeze | 90.9 (87.8 to 93.7) | 1.03 (0.82 to 1.11) | 0.81 (0.78 to 0.91) | 0.1 (0 to 0.7) | 4.2 (4.1 to 4.2) | 12 (10 to 13) | 0.01 (0.01 to 0.01) | 1 / 1 |
| I3b own consumer, no write freeze | 89.3 (82.9 to 94.7) | 0.97 (0.78 to 1.02) | 0.86 (0.70 to 0.91) | 0.5 (0 to 0.8) | 4.2 | 12 (10 to 13) | 0.01 (0.01 to 0.01) | 1 / 1 |

## What the application sees (V3, P1)

Median over the runs. Phases: before = the load before the migration (without the setup of the script), copy, ongoing = ongoing replication, switch, after = operation on the target until the load stops (the consistency check runs after it). Response times of the successful requests (reads and writes), nearest rank. P1 compares the copy and the ongoing replication with the phase before.

| Iteration | Reads ok (%) | p50 / p95 / p99 before (ms) | p50 / p95 / p99 copy (ms) | p50 / p95 / p99 ongoing (ms) | p50 / p95 / p99 switch (ms) | p50 / p95 / p99 after (ms) |
| --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 100 | 3.5 / 8.5 / 9.7 | 3.5 / 6.7 / 9.8 | - / - / - | 3.5 / 6.7 / 10.3 | 5.5 / 12.8 / 15.9 |
| I1 logical replication | 100 | 3.5 / 8.6 / 10.3 | 3.6 / 8.9 / 11.1 | 3.5 / 8.7 / 10.1 | 3.7 / 8.5 / 17.9 | 5.6 / 13.6 / 15.8 |
| I2 Debezium and JDBC sink | 100 | 3.5 / 8.7 / 10 | 3.5 / 8.7 / 10.2 | 3.5 / 8.6 / 10.4 | 3.6 / 7.2 / 11.6 | 5.1 / 12 / 13.6 |
| I3a own consumer, write freeze | 100 | 3.5 / 8.6 / 10.1 | 3.5 / 8.8 / 10.2 | 3.5 / 8.5 / 9.9 | 3.7 / 9.1 / 15.2 | 5.3 / 12.3 / 14.4 |
| I3b own consumer, no write freeze | 100 | 3.5 / 8.9 / 10.4 | 3.5 / 8.9 / 10.3 | 3.5 / 8.7 / 10 | 5.1 / 12.9 / 17.1 | 5.2 / 12.6 / 14.5 |

| Iteration | Throughput before (ok/s) | Throughput copy (ok/s) | Throughput ongoing (ok/s) | Throughput switch (ok/s) | Throughput after (ok/s) | p95 copy / before | Throughput copy / before | p95 ongoing / before | Throughput ongoing / before |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 20 | 15.13 | - | 15.13 | 20 | 0.79 | 0.76 | - | - |
| I1 logical replication | 20 | 20 | 19.99 | 15.96 | 20 | 1.04 (1 to 1.09) | 1 (1.00 to 1) | 1 (0.98 to 1.02) | 1.00 (1.00 to 1) |
| I2 Debezium and JDBC sink | 20 | 20 | 20 | 15.13 | 20 | 1 (0.99 to 1.02) | 1 (1.00 to 1) | 0.99 (0.98 to 1.02) | 1 (1.00 to 1) |
| I3a own consumer, write freeze | 20 | 20 | 20 | 15.82 | 20 | 1.01 (0.97 to 1.05) | 1 | 0.99 (0.97 to 1.02) | 1 (1.00 to 1) |
| I3b own consumer, no write freeze | 20 | 20 | 20 | 20.03 | 20 | 1.01 (0.94 to 1.05) | 1 (1.00 to 1) | 0.98 (0.94 to 1.02) | 1 (1 to 1.00) |

| Iteration | Write p95 before (ms) | Write p95 copy (ms) | Write p95 ongoing (ms) | Write p95 switch (ms) | Write p95 after (ms) |
| --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 9.5 | - | - | 19.4 | 15.3 |
| I1 logical replication | 10 | 10.4 | 10 | 15.7 | 15.2 |
| I2 Debezium and JDBC sink | 9.7 | 9.9 | 9.8 | 15.9 | 13.4 |
| I3a own consumer, write freeze | 9.8 | 10 | 9.6 | 15.2 | 13.9 |
| I3b own consumer, no write freeze | 10.1 | 10 | 9.7 | 14.3 | 14.2 |

## Iteration 3: what the cutover costs (and R2 in I3b)

Events the consumer skipped before the start marker, rows the application wrote on the target (target_writes), events skipped because the target wins or because they violate a constraint, mailboxes whose counters are not the sum of their messages, the lag of the consumer at the flip, and in I3b the drop of the triggers at the end of the cutover: the time in the database (lock waits included) and the time from lag_null to trigger_entfernt (script included). Sums, the times as median (min to max).

| Iteration | Skipped before start | Rows in target_writes | Skipped: target wins | Skipped: violation | Counters off (source / target) | Lag at the flip (ms) | Drop of the triggers (ms) | lag_null to trigger_entfernt (s) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I3a own consumer, write freeze | 0 | - | - | - | - / - | - | - | - |
| I3b own consumer, no write freeze | 0 | 415 | 0 | 0 | 0 / 0 | 0 | 164 (159 to 177) | 1.1 |

## Abort runs (B2)

The migration is aborted after the ongoing replication, before the freeze. B2: no failed write and no slot on the source afterwards. K3 is checked in the source.

| Iteration | Runs | Failed writes | Slots afterwards | K3 missing / dup. / diff. | B2 |
| --- | --- | --- | --- | --- | --- |
| I1 logical replication | 1 | 0 | 0 | 0 / 0 / 0 | met (1/1) |
| I2 Debezium and JDBC sink | 1 | 0 | 0 | 0 / 0 / 0 | met (1/1) |
| I3a own consumer, write freeze | 1 | 0 | 0 | 0 / 0 / 0 | met (1/1) |
| I3b own consumer, no write freeze | 1 | 0 | 0 | 0 / 0 / 0 | met (1/1) |
