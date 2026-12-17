## Runs and versions (10gb)

| Iteration | Runs | Load seeds | Series (version of tool-migration) | Data (GB) |
| --- | --- | --- | --- | --- |
| I0 dump and restore | 1 | 1 | series-20261126T090615Z (2f5a7fc) | 10.24 |
| I1 logical replication | 5 | 1,2,3,4,5 | series-20261126T090615Z (2f5a7fc), series-20261127T021732Z (2f5a7fc) | 10.25 (10.21 to 10.27) |
| I2 Debezium and JDBC sink | 5 | 1,2,3,4,5 | series-20261126T090615Z (2f5a7fc), series-20261127T021732Z (2f5a7fc) | 10.25 (10.21 to 10.26) |
| I3a own consumer, write freeze | 5 | 1,2,3,4,5 | series-20261126T090615Z (2f5a7fc), series-20261127T021732Z (2f5a7fc) | 10.25 (10.20 to 10.28) |
| I3b own consumer, no write freeze | 5 | 1,2,3,4,5 | series-20261126T090615Z (2f5a7fc), series-20261127T021732Z (2f5a7fc) | 10.26 (10.19 to 10.26) |

## Requirements (chapter 4.2)

Met when the criterion holds in all runs (m of n runs). "-": not measured by the runs or not applicable (I0 is the status quo; B2 comes from the abort runs, V1 from the comparison of two sizes).

| Iteration | V2 | V3 | K1 | K2 | K3 | K4 | K5 | P1 | P2 | B1 | B2 | B3 | R2 | R3 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | not met (0/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | met (1/1) | - | - | - | - | met (1/1) | - | met (1/1) |
| I1 logical replication | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | not met (2/5) | met (5/5) | met (5/5) | - | met (5/5) | - | met (5/5) |
| I2 Debezium and JDBC sink | not met (4/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | - | met (5/5) | - | met (5/5) |
| I3a own consumer, write freeze | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | - | met (5/5) | - | met (5/5) |
| I3b own consumer, no write freeze | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | met (5/5) | - | met (5/5) | met (5/5) | met (5/5) |

## V1: downtime at 10gb against 1gb

Median of the downtime (s); met when the median at the larger size is at most 5 s above the one at the smaller.

| Iteration | Downtime 10gb (s) | Downtime 1gb (s) | Difference (s) | V1 |
| --- | --- | --- | --- | --- |
| I0 dump and restore | 878.8 | 131.5 | 747.3 | not met |
| I1 logical replication | 13.4 | 4.9 | 8.5 | not met |
| I2 Debezium and JDBC sink | 28.1 | 26.5 | 1.6 | met |
| I3a own consumer, write freeze | 8.6 | 7.8 | 0.8 | met |
| I3b own consumer, no write freeze | 0 | 0 | 0 | met |

## Downtime and switch (V2)

Downtime = sum of the windows in which writes fail (a window opens with a failed write and closes with the next successful one; a timeout of the client counts as failed). The span from the first to the last failed write for comparison. Failed writes outside the switch: before its start or after its end (± 2 s). Median (minimum to maximum).

| Iteration | Copy (s) | Ongoing replication (s) | Downtime (s) | Windows | First to last failed write (s) | Freeze to switch (s) | Switch (s) | Failed writes | Outside the switch | 503 / timeout / other |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 874.3 | - | 878.8 | 1 | 878.5 | 879.4 | 879.4 | 4336 | 0 | 4336 / 0 / 0 |
| I1 logical replication | 392.5 (305.4 to 410.9) | 126 (125.4 to 127.2) | 13.4 (10.7 to 15) | 1 | 13.1 (10.3 to 14.8) | 13.9 (11.3 to 15.5) | 13.9 (11.3 to 15.5) | 65 (40 to 76) | 0 | 312 / 0 / 0 |
| I2 Debezium and JDBC sink | 792.5 (744.1 to 822.5) | 122.5 (120.1 to 134.3) | 28.1 (24.6 to 32) | 1 | 27.8 (24.3 to 31.8) | 28.9 (25.2 to 32.5) | 28.9 (25.2 to 32.5) | 136 (125 to 171) | 0 | 707 / 0 / 0 |
| I3a own consumer, write freeze | 819.7 (727.6 to 856.9) | 126.3 (125.3 to 128) | 8.6 (8.2 to 9.3) | 1 | 8.4 (8.1 to 8.6) | 9.3 (8.9 to 9.6) | 9.3 (8.9 to 9.6) | 48 (45 to 56) | 0 | 246 / 0 / 0 |
| I3b own consumer, no write freeze | 831 (813 to 907.5) | 129 (127.7 to 131) | 0 | 0 | 0 | - | 8.7 (8.5 to 9.1) | 0 | 0 | 0 / 0 / 0 |

## Consistency (K1 to K5)

Consistency check of the administration service on the target in the snapshot exported at the end of the migration (I3b without the keys of target_writes). K3: every acknowledged write (created messages) looked up in the target. Sums over the runs; K4 mid and end the largest value of a run.

| Iteration | Check ok | Tables deviating | Row counts / missing / additional keys | Checksums different | FK violations | Sequences behind | Excluded keys | K3 acknowledged / found / missing / dup. / diff. | K4 mid / end (max) | Failed writes after the switch |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 1/1 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 976 / 976 / 0 / 0 / 0 | - / - | 0 |
| I1 logical replication | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 11780 / 11780 / 0 / 0 / 0 | - / - | 0 |
| I2 Debezium and JDBC sink | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 17918 / 17918 / 0 / 0 / 0 | - / - | 0 |
| I3a own consumer, write freeze | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 0 | 18156 / 18156 / 0 / 0 / 0 | 0 / 0 | 0 |
| I3b own consumer, no write freeze | 5/5 | 0 | 0 / 0 / 0 | 0 | 0 | 0 | 351 | 18981 / 18981 / 0 / 0 / 0 | 0 / 0 | 0 |

## Lag and WAL (P2, B1, B3)

Lag in time from the probe (one row per second in migration.marker, arrival − creation): the largest value in the copy and in the ongoing replication, its p95 there, and after how many seconds of ongoing replication it was below 5 s for good. Catch-up: freeze to lag_null. WAL held back: the largest value of wal.csv, also as a share of the free storage of the source at the start. Gaps: the largest interval between two probes / two samples.

| Iteration | Lag max copy (s) | Lag max ongoing (s) | Lag p95 ongoing (s) | Below 5 s after (s) | Catch-up (s) | WAL held back (MiB) | of the free storage (%) | Gaps probe / WAL (s) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I1 logical replication | 17.6 (1.8 to 22.6) | 0.06 (0.01 to 0.16) | 0.01 (0.01 to 0.02) | 0.5 (0.2 to 0.9) | 2.5 (2.4 to 2.5) | 274 (5 to 516) | 0.27 (0.01 to 0.51) | 2 / 2 |
| I2 Debezium and JDBC sink | 606.6 (595.8 to 692.2) | 0.92 (0.73 to 1.04) | 0.89 (0.68 to 0.94) | 0.7 (0 to 0.8) | 22.9 (19.2 to 26.8) | 3799 (2987 to 3988) | 3.83 (3.02 to 3.93) | 2 / 2 |
| I3a own consumer, write freeze | 754.1 (664.3 to 797.6) | 0.96 (0.93 to 1.01) | 0.91 (0.71 to 0.92) | 0.4 (0 to 1) | 4.2 (4.2 to 4.3) | 278 (16 to 3483) | 0.28 (0.02 to 3.46) | 1 / 2 |
| I3b own consumer, no write freeze | 751.8 (741.6 to 788.6) | 0.96 (0.90 to 1.23) | 0.88 (0.76 to 0.88) | 0.5 (0.2 to 0.8) | 4.2 (4.2 to 4.3) | 3587 (16 to 3716) | 3.59 (0.02 to 3.68) | 2 / 2 |

## What the application sees (V3, P1)

Median over the runs. Phases: before = the load before the migration (without the setup of the script), copy, ongoing = ongoing replication, switch, after = operation on the target until the load stops (the consistency check runs after it). Response times of the successful requests (reads and writes), nearest rank. P1 compares the copy and the ongoing replication with the phase before.

| Iteration | Reads ok (%) | p50 / p95 / p99 before (ms) | p50 / p95 / p99 copy (ms) | p50 / p95 / p99 ongoing (ms) | p50 / p95 / p99 switch (ms) | p50 / p95 / p99 after (ms) |
| --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 100 | 4.3 / 16.1 / 22.9 | 3.9 / 8.6 / 13.6 | - / - / - | 3.9 / 8.6 / 13.6 | 6.2 / 32.8 / 147.1 |
| I1 logical replication | 100 | 4.3 / 16.1 / 22.6 | 4.7 / 19.8 / 28.9 | 4.1 / 9.2 / 11.1 | 4 / 11.5 / 36.4 | 7 / 32.2 / 43.9 |
| I2 Debezium and JDBC sink | 100 | 4.1 / 15.8 / 20.9 | 3.9 / 13.9 / 26.7 | 3.7 / 8.9 / 10.5 | 3.8 / 7.7 / 14.9 | 6.4 / 14.7 / 17.7 |
| I3a own consumer, write freeze | 100 | 4.2 / 16 / 21.5 | 3.8 / 9.4 / 12.4 | 3.5 / 8.8 / 10.5 | 3.7 / 11.9 / 18.7 | 6.3 / 14 / 16.3 |
| I3b own consumer, no write freeze | 100 | 4.1 / 15.9 / 23.2 | 3.8 / 14.2 / 27.9 | 3.6 / 8.7 / 10.2 | 6.7 / 15 / 19.6 | 5.3 / 12.6 / 15.7 |

| Iteration | Throughput before (ok/s) | Throughput copy (ok/s) | Throughput ongoing (ok/s) | Throughput switch (ok/s) | Throughput after (ok/s) | p95 copy / before | Throughput copy / before | p95 ongoing / before | Throughput ongoing / before |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 20 | 15.07 | - | 15.07 | 20 | 0.53 | 0.75 | - | - |
| I1 logical replication | 20 | 20 | 19.99 | 15.45 | 20 | 1.24 (0.86 to 1.32) | 1 | 0.59 (0.55 to 1.06) | 1.00 (1.00 to 1) |
| I2 Debezium and JDBC sink | 20 | 20 | 20 | 15.02 | 20 | 0.87 (0.79 to 0.94) | 1 | 0.57 (0.55 to 0.58) | 1 (1.00 to 1) |
| I3a own consumer, write freeze | 20 | 20 | 20 | 14.74 | 20 | 0.77 (0.59 to 1.04) | 1 | 0.56 (0.49 to 0.99) | 1 (1.00 to 1) |
| I3b own consumer, no write freeze | 20 | 20 | 20 | 20.03 | 20 | 0.79 (0.57 to 0.97) | 1 | 0.55 (0.49 to 0.60) | 1 (1 to 1.00) |

| Iteration | Write p95 before (ms) | Write p95 copy (ms) | Write p95 ongoing (ms) | Write p95 switch (ms) | Write p95 after (ms) |
| --- | --- | --- | --- | --- | --- |
| I0 dump and restore | 21.8 | - | - | 24.8 | 124.8 |
| I1 logical replication | 20.8 | 26.8 | 10.5 | 45.7 | 39.4 |
| I2 Debezium and JDBC sink | 20 | 23.3 | 10.3 | 20.7 | 14.4 |
| I3a own consumer, write freeze | 20.8 | 10.9 | 10.2 | 19.7 | 14 |
| I3b own consumer, no write freeze | 21.9 | 24 | 9.9 | 14.9 | 14.6 |

## Iteration 3: what the cutover costs (and R2 in I3b)

Events the consumer skipped before the start marker, rows the application wrote on the target (target_writes), events skipped because the target wins or because they violate a constraint, mailboxes whose counters are not the sum of their messages, the lag of the consumer at the flip, and in I3b the drop of the triggers at the end of the cutover: the time in the database (lock waits included) and the time from lag_null to trigger_entfernt (script included). Sums, the times as median (min to max).

| Iteration | Skipped before start | Rows in target_writes | Skipped: target wins | Skipped: violation | Counters off (source / target) | Lag at the flip (ms) | Drop of the triggers (ms) | lag_null to trigger_entfernt (s) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| I3a own consumer, write freeze | 0 | - | - | - | - / - | - | - | - |
| I3b own consumer, no write freeze | 0 | 351 | 0 | 0 | 0 / 0 | 0 | 170 (165 to 179) | 1.1 (1.1 to 1.2) |
