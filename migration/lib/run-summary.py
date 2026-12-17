#!/usr/bin/env python3
"""One line of summary.csv for one run directory of run-experiment.sh (the figures of lib/runfigures.py).

Usage: run-summary.py RUN_DIR [DATA_SEED]   prints the CSV line (the data seed is not in the run directory)
       run-summary.py --header           prints the header

All times come from ereignisse.csv (stamped by the administration service), anfragen.csv (the load generator), verzoegerung.csv and
wal.csv (the servers), not from the clocks of the scripts. True/False of the requirements are written as 1/0, a missing value as empty.
"""
import csv
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import runfigures  # noqa: E402

PHASES = ("before", "copy", "ongoing", "switch", "after")
HEADER = (
    ["iteration", "data_seed", "load_seed", "run_dir", "aborted", "tool_migration_commit", "data_bytes_source", "free_storage_bytes_source",
     "postgresql_source", "postgresql_target",
     # times of the migration
     "copy_s", "ongoing_s", "freeze_to_lag_null_s", "freeze_to_switch_s", "switch_s",
     # what the clients saw
     "downtime_s", "downtime_windows", "first_to_last_failed_write_s", "requests", "reads", "writes", "failed_reads", "failed_writes",
     "failed_reads_pct", "failed_writes_pct", "read_availability_pct", "errors_503", "errors_timeout", "errors_other",
     "failed_writes_outside_switch", "failed_writes_after_switch"]
    + [f"{kind}_p{p}_{phase}_ms" for phase in PHASES for kind in ("read", "write", "all") for p in (50, 95, 99)]
    + [f"throughput_{phase}_per_s" for phase in PHASES]
    + ["p95_ratio_copy", "throughput_ratio_copy", "p95_ratio_ongoing", "throughput_ratio_ongoing",
       # K3 and the consistency check
       "acknowledged_writes", "found", "missing", "duplicated", "different", "unknown",
       "consistency_result", "consistency_s", "tables_checked", "tables_deviating", "row_count_differences", "missing_keys", "additional_keys",
       "checksum_differences", "fk_violations", "sequences_behind", "excluded_keys", "k4_fk_mid", "k4_fk_end",
       # lag and WAL
       "probes", "probe_max_gap_s", "lag_max_copy_ms", "lag_max_ongoing_ms", "lag_p95_ongoing_ms", "p2_below_after_s", "lag_at_flip_ms",
       "max_held_back_bytes", "max_lag_bytes", "wal_samples", "wal_max_gap_s", "held_back_pct_of_free",
       # the rest
       "replication_errors", "fk_validation_s", "self_fk_validation_s", "skipped_before_start", "skipped_target_writes", "skipped_violations",
       "target_writes_rows", "counter_deviations_source", "counter_deviations_target", "trigger_removed_s", "trigger_drop_ms",
       "trigger_drop_attempts", "cutover_end_after_lag_null_s", "slots_after_abort"]
    + [column for _, column in runfigures.REQUIREMENTS]
)


def value(v):
    if v is None:
        return ""
    if isinstance(v, bool):
        return int(v)
    if isinstance(v, float) and v.is_integer():
        return int(v)
    return v


def main():
    writer = csv.writer(sys.stdout, lineterminator="\n")
    if sys.argv[1] == "--header":
        writer.writerow(HEADER)
        return
    f = runfigures.figures(sys.argv[1])
    f["data_seed"] = sys.argv[2] if len(sys.argv) > 2 else ""
    writer.writerow([value(f.get(name)) for name in HEADER])


if __name__ == "__main__":
    main()
