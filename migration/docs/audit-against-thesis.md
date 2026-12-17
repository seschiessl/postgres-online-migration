# Audit: the prototype and its measurement against the thesis (26.11.2026)

Before the final series (path A: all iterations, 5 rounds, 1 GB and 10 GB, one version of the scripts, the summative evaluation of chapter 6), the prototype and the measurement chain were checked against what the thesis promises: the requirements catalog (chapter 4.2, `tab:anforderungen`), the metrics and method rules (chapter 3.3, `tab:metriken`), the outline of chapters 5 and 6, the research diary and the data format of `ergebnisse/README.md` in the thesis repository.

Sources: the scripts on `main` (`becc526`), `lib/run-summary.py` and `lib/analyse-series.py`, the administration service (`main`, with `targetSnapshot`), the consumer, the results in `results/` (the series of 23. to 25.11.2026 and the I3b run of 26.11.2026); the thesis on branch `feat/chapter-3-draft` with its uncommitted changes. The code side was inventoried by a sub-agent and the claims with the largest consequences were checked again (marked *checked*).

## Result in short

The prototype does what the thesis needs on the side of the procedures. Each iteration migrates correctly, and the new C1 and consistency check work. **The measurement and its evaluation do not yet deliver what chapters 3 and 4.2 promise.** Several requirements are measured but not evaluated, some are not measured in the form the criterion asks for, and two are not measured at all. On the thesis side the research diary is empty, and three framing decisions are open. **If the final series ran now, P1, P2, B1, B2 and B3 could not be evaluated as defined, and K1, K2, K4 and K5 would only exist as raw files.**

## Requirements

Legend: **ok** measured and evaluated as defined · **raw** measured, not evaluated · **diff** measured, but not as defined · **no** not measured · n/a not applicable.

| ID | Criterion (chapter 4.2) | I0 | I1 | I2 | I3a | I3b | What is missing |
| --- | --- | --- | --- | --- | --- | --- | --- |
| V1 | median downtime at 10 GB at most 5 s above 1 GB | diff | diff | diff | diff | diff | Two series and the comparison of the medians (by hand today). The downtime itself is defined differently (see V2). |
| V2 | downtime at most 30 s, only during the switch | diff | diff | diff | diff | diff | The downtime is the span from the first to the last failed write, not the sum of windows. "Only during the switch" is not checked: there is no count of failed writes outside the window. |
| V3 | at least 99.9 % of the reads succeed | ok | ok | ok | ok | ok | Not in `summary.csv`, only in the output of `analyse-series.py`. |
| K1 | equal row counts, no missing or additional keys | raw | raw | raw | raw | raw | `konsistenz.csv` since 26.11.2026, **not read by `run-summary.py` or `analyse-series.py`** (*checked*). |
| K2 | equal checksum per table | raw | raw | raw | raw | raw | as K1 |
| K3 | every acknowledged write exactly once in the target | ok | ok | ok | ok | ok | Only `createMessage` is verified, updates and deletes (40 % of the writes) are not; K1/K2 cover them, except the keys excluded in I3b. |
| K4 | no foreign key violation after the switch | raw | raw | raw | ok | ok | I0 to I2 only in `konsistenz.csv`. "Mid" is one sample after the copy (I3 only). |
| K5 | no key errors after the switch, sequences above the highest key | raw | raw | raw | raw | raw | `sequenz_ok` not evaluated; key errors after the switch are not counted (only the 503s are). |
| P1 | in copy **and ongoing replication** p95 at most +20 %, throughput at most −10 % | diff | diff | diff | diff | diff | Phases are only before / copy / after. **There is no phase of ongoing replication**: the freeze follows the end of the copy within 0 to 7 s. No ratio against the baseline per run. The `before` phase contains the setup of the script (up to 77 s). |
| P2 | after the copy the lag falls below 5 s **and stays there** until the switch | n/a | no | no | diff | diff | Lag in time only in I3 (and coarse: `marker_lag_ms` every 10 s, `consumer_lag_ms` only the apply backlog). I1 has bytes, I2 bytes and records. No maximum, no "stays below". Without a phase of ongoing replication there is no "until the switch". |
| B1 | WAL held back at most 10 % of the **free storage at the start** | n/a | diff | diff | diff | diff | The free storage at the start is not recorded. Samples every 8 to 17 s. |
| B2 | after an abort: no failed writes, no slot | no | no | no | no | no | No abort mode. After an abort behind the freeze the source **stays frozen** (the scripts never lift it), so the criterion would fail. A failed run leaves no `anfragen.csv` in the results. |
| B3 | lag and events without gaps for every run | ok / n/a | diff | diff | diff | diff | `replikation.csv` every 8 to 17 s, **0 or 1 sample between freeze and `lag_null`**; no gap check. The thesis format (`ergebnisse/README.md`) says every 1 s. |
| R1 | no superuser | diff | diff | diff | diff | diff | Holds by design of the roles; nothing checks or records it (`rolsuper`, memberships). Fine for a qualitative statement. |
| R2 | no change on the source; target interventions gone at the end of the switch | diff | diff | diff | diff | ok | I3b measures it (`trigger_entfernt`, `trigger_drop_ms`), but nothing evaluates it. No schema comparison before and after. I2 writes one no-op update to `mailbox` after the freeze (a new row version, no change of content). |
| R3 | PostgreSQL 18 on both sides | ok | ok | ok | ok | ok | Major version per series in `meta.txt`; the minor version only in `findings.md`. |

## Metrics and method rules (chapter 3.3)

| Promise | State |
| --- | --- |
| Downtime = sum of the windows in which writes fail or exceed the time limit | Span first to last failed write; the time limit is the 5 s timeout of the client only. Equal to the sum as long as the failures are contiguous (they were in every run so far). |
| Failed requests: number **and share**, reads and writes | Numbers yes, shares no (except the read availability). |
| Response time: **median, p95, p99** per phase | p95 only. |
| Throughput per phase | yes, reads and writes together |
| Replication lag in time, over time, maximum, time to catch up after the freeze | Only I3 in time; catch-up = `freeze_to_lag_null_s` in the CSV, not printed. For I0 `lag_null` equals the end of the copy (meaningless). |
| WAL held back, maximum | yes (main slot only) |
| Data consistency per table after the switch | raw only (see K1) |
| Phases: before, copy, ongoing replication, switch, operation on the target | before / copy / after. **The `after` phase contains the consistency check** (*checked*: write p95 796 ms during the check against 18 ms outside it, I3b at 1 GB; at 10 GB the check takes minutes), the K4 and counter checks and the cleanup. |
| 5 runs, median / min / max per metric | yes for the evaluated metrics |
| Setup with versions and configuration | per series: hash of tool-migration, SKU, major version, storage. Not: minor version, real data size, free storage, images of the services, Connect and consumer, per-run hash. |
| "Met if the criterion holds in all runs" | No automatic check; readable from min/max for the evaluated metrics. |

## Thesis side

1. **The research diary is empty.** `forschungstagebuch/` has the template only. Chapter 3.3 makes it the only qualitative source (entries "close to the events"), chapter 6.3 and the design recommendations of chapter 7 build on it. The decisions and obstacles are documented elsewhere (commits, pull requests, `findings.md`, `i3-design.md`, the `CLAUDE.md` of the thesis), so entries can be reconstructed from them, **marked as reconstructed with their sources**, and written as they happen from now on.
2. **3a and 3b are not in the thesis.** Chapters 3 and 5 speak of three iterations. By chapter 3.2 the next iteration follows from requirements that the previous one misses; 3a meets V2 (about 10 s). How 3b is framed (a second pass of the design cycle inside I3, an additional variant, or an outlook; `i3-design.md`, open point 5) decides whether it belongs to the summative series.
3. **Dump/Restore (I0) is no iteration** (chapter 3.2) but the status quo of chapter 4.1, where "describe only or measure once" is still open. Five runs per size are not required by the method; an I0 run at 10 GB costs about 15 minutes of freeze plus the seed.
4. **`ergebnisse/README.md` defines a data interface that the prototype does not follow.** It defines the place `ergebnisse/<iteration>/<lauf>/`, a `lauf.yaml` with the commit of the prototype, and `replikation.csv` every 1 s with `lag_sekunden`. The file itself says to adjust it "before the first real runs". One side has to follow the other.
5. **Chapter 3.3 has five phases, the analysis three.** A phase of ongoing replication needs a hold time after the copy in the scripts. That is a change of the procedure, but a neutral one: the iterations wait in steady state under load before they freeze.

## What to do before the series

Ordered by dependency. The size is a rough guess.

| # | Change | For | Size |
| --- | --- | --- | --- |
| 1 | **Run the consistency check after the load has stopped** (the script waits for a signal of `run-experiment.sh` after `lauf_ende`, then checks, then closes the snapshot), so that the `after` phase is operation on the target. | P1, phases | medium |
| 2 | **Hold time of ongoing replication** (`HOLD_SECONDS`, e.g. 120 s) between the end of the copy and the freeze or flip in I1 to I3, as its own phase. | P1, P2 | small |
| 3 | **Common lag in time for I1, I2, I3**: a probe that inserts a row with a timestamp into a table of the schema `migration` on the source every second (in the publication, as the marker of I3) and reads the newest one on the target; lag = now − newest arrived timestamp. Sampled every 1 s by a background sampler, also during freeze and drain, together with the WAL held back. | P2, B1, B3 | medium to large (I2 needs the table in the sink) |
| 4 | **Free storage of the source at the start** per run (Azure metric `storage_used` against the provisioned size, or the same through the server). | B1 | small |
| 5 | **Abort mode** (`ABORT_AT=after_copy` or `in_freeze`): the run aborts at a defined point, the freeze is lifted, the slot is removed; `run-experiment.sh` collects the files of a failed run as well. Decide how many abort runs (one per iteration, or five). | B2 | medium |
| 6 | **Evaluation**: `run-summary.py` and `analyse-series.py` read `konsistenz.csv` (result, rows, keys, checksums, foreign keys, sequences per table) and the notes of I3b; downtime as a sum of windows (and the span for comparison); failed writes outside the switch window and by code; p50 / p95 / p99 per phase; shares of failed requests; time lag maximum and time below 5 s; free storage and B1 share; real data size; the V1 comparison of two series; a pass/fail table per requirement and run. | all | medium to large |
| 7 | **Versions per run**: hash of tool-migration, digests of the images (administration, mailbox, consumer, Connect), minor version of PostgreSQL, in `meta.txt` or a `lauf.yaml` per run. | method | small |
| 8 | Data interface: adjust `ergebnisse/README.md` to the format of the prototype (or the other way round) and copy the results of the final series there. | thesis | small |

Can stay a stated limitation: K3 only for created messages; K4 "mid" as one sample; R1 by design; the span of planned start times (resolution about 0.2 s at 5 writes per second); events stamped by the service clock.

## Decisions for the user

1. **Downtime:** implement the sum of windows as defined (a window runs from a failed write to the next successful one), or change the definition in chapter 3.3 to the span? *Proposal: implement the sum, report the span as a check.*
2. **Phase of ongoing replication:** add the hold time (changes the procedure for all iterations equally)? *Proposal: yes, 120 s.*
3. **P2 in time for all iterations** with a probe table in the schema `migration` (as the marker of I3; it is no change of the application tables, R2)? *Proposal: yes.*
4. **B2:** how many abort runs, at which point? *Proposal: one abort per iteration after the copy (I1 to I3), the criterion checked in each.*
5. **3b:** part of the summative series or not, and how the thesis frames it.
6. **I0:** measure in the series, measure once per size, or describe only?
7. **Research diary:** reconstruct the entries from the existing records (marked as such), and write it as the work goes on from now?
8. **Data interface:** the thesis follows the prototype or the other way round?
