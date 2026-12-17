#!/usr/bin/env python3
"""Evaluation of the series of the experiments: per iteration the requirements of chapter 4.2 (met in how many runs) and median, minimum
and maximum of every figure over the runs.

Usage: analyse-series.py [--results DIR] [--size 10gb] [--compare-size 1gb] [--series NAME ...] [--all]
                         [--runs-csv FILE] [--stats-csv FILE] [--box-csv FILE [--metric NAME]]

Reads results/series-*/summary.csv and meta.txt (written by run-series.sh) to find the runs, and computes every figure from the run
directory itself (lib/runfigures.py), so an older summary.csv with fewer columns does not matter. Prints Markdown tables (for
docs/findings.md or to copy into the thesis); --runs-csv writes one line per run, --stats-csv one line per iteration and metric (median,
minimum, maximum and the quartiles), --box-csv one line per iteration of one metric for a box plot, all comma separated with a decimal
point, so that pgfplots or a spreadsheet can read them.

Which runs are used: only the series of the given size (default 10gb). When the same run (iteration and load seed) is in several series,
the latest one counts (a run that was repeated after a fix replaces the old one); --all keeps every run and --series NAME... takes only the
named series directories. Abort runs (B2) are reported on their own and are not part of the other tables. --compare-size adds the
comparison of V1 (the median downtime at --size against the one at --compare-size).

A requirement is met when its criterion holds in all runs of the iteration (chapter 3.3): the table gives "met in m of n runs"; a "-" means
that the runs do not measure it (an iteration without replication, an older run).
Python 3, standard library only.
"""
import argparse
import csv
import os
import re
import statistics
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import runfigures  # noqa: E402

ITERATIONS = ["i0", "i1", "i2", "i3a", "i3b"]
NAMES = {
    "i0": "I0 dump and restore",
    "i1": "I1 logical replication",
    "i2": "I2 Debezium and JDBC sink",
    "i3a": "I3a own consumer, write freeze",
    "i3b": "I3b own consumer, no write freeze",
}
PHASES = ("before", "copy", "ongoing", "switch", "after")
V1_LIMIT_S = 5.0


def number(v):
    if isinstance(v, bool):
        return float(v)
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def read_meta(series):
    meta = (series / "meta.txt").read_text() if (series / "meta.txt").exists() else ""
    size = re.search(r"size: (\w+)", meta)
    version = re.search(r"^tool-migration: (\S*)", meta, re.MULTILINE)
    return (size.group(1) if size else ""), (version.group(1) if version else "")


def load(results, size, only, keep_all):
    runs = []
    for series in sorted(results.glob("series-*")):
        if only and series.name not in only:
            continue
        series_size, version = read_meta(series)
        if (not only and series_size != size) or not (series / "summary.csv").exists():
            continue
        with open(series / "summary.csv", newline="") as f:
            for row in csv.DictReader(f):
                run_dir = series / "runs" / row["run_dir"]
                if not run_dir.exists():
                    continue
                figures = runfigures.figures(run_dir)
                figures.update(series=series.name, version=figures.get("tool_migration_commit") or version, size=series_size,
                               data_seed=row.get("data_seed", ""), load_seed=str(figures.get("load_seed") or row.get("load_seed", "")))
                runs.append(figures)
    if not keep_all:
        latest = {}
        for row in runs:  # the series are sorted by time: a later run of the same round replaces the earlier one
            latest[(row["iteration"], row["load_seed"], row["aborted"])] = row
        runs = list(latest.values())
    return runs


def stats(values):
    values = [v for v in values if v is not None]
    if not values:
        return None
    # Quartiles by the inclusive method (the same as a spreadsheet's QUARTILE.INC); one value is its own quartile.
    q1, _, q3 = statistics.quantiles(values, n=4, method="inclusive") if len(values) > 1 else (values[0], None, values[0])
    return {"n": len(values), "median": statistics.median(values), "min": min(values), "max": max(values), "sum": sum(values), "q1": q1, "q3": q3}


def column(rows, name, scale=1.0):
    return [None if number(r.get(name)) is None else number(r.get(name)) * scale for r in rows]


def fmt(value, decimals=1):
    if value is None:
        return "-"
    if abs(value - round(value)) < 1e-9:
        return str(int(round(value)))
    return f"{value:.{decimals}f}"


def span(rows, name, decimals=1, scale=1.0):
    """"median (min to max)" of a column, "-" if no run has a value."""
    s = stats(column(rows, name, scale))
    if s is None:
        return "-"
    if s["min"] == s["max"]:
        return fmt(s["median"], decimals)
    return f"{fmt(s['median'], decimals)} ({fmt(s['min'], decimals)} to {fmt(s['max'], decimals)})"


def median(rows, name, scale=1.0):
    s = stats(column(rows, name, scale))
    return None if s is None else s["median"]


def total(rows, name):
    s = stats(column(rows, name))
    return "-" if s is None else fmt(s["sum"], 0)


def worst(rows, name):
    s = stats(column(rows, name))
    return "-" if s is None else fmt(s["max"], 0)


def met(rows, name):
    """"met (m/n)" / "not met (m/n)" / "-": a requirement is met when it holds in every run that measures it."""
    values = [r.get(name) for r in rows if r.get(name) is not None]
    if not values:
        return "-"
    good = sum(1 for v in values if v)
    return f"{'met' if good == len(values) else 'not met'} ({good}/{len(values)})"


def table(header, lines):
    out = ["| " + " | ".join(header) + " |", "| " + " | ".join("---" for _ in header) + " |"]
    out += ["| " + " | ".join(str(c) for c in line) + " |" for line in lines]
    return "\n".join(out)


def report(runs, size, other_runs, other_size):
    normal = [r for r in runs if not r["aborted"]]
    aborts = [r for r in runs if r["aborted"]]
    groups = {i: [r for r in normal if r["iteration"] == i] for i in ITERATIONS}
    present = [i for i in ITERATIONS if groups[i]]

    print(f"## Runs and versions ({size})\n")
    print(table(["Iteration", "Runs", "Load seeds", "Series (version of tool-migration)", "Data (GB)"], [
        [NAMES[i], len(groups[i]), ",".join(sorted({r["load_seed"] for r in groups[i]})),
         ", ".join(sorted({f"{r['series']} ({r['version'] or '?'})" for r in groups[i]})), span(groups[i], "data_bytes_source", 2, 1e-9)]
        for i in present]))

    print("\n## Requirements (chapter 4.2)\n")
    print("Met when the criterion holds in all runs (m of n runs). \"-\": not measured by the runs or not applicable "
          "(I0 is the status quo; B2 comes from the abort runs, V1 from the comparison of two sizes).\n")
    header = ["Iteration"] + [req for req, _ in runfigures.REQUIREMENTS]
    print(table(header, [[NAMES[i]] + [met(groups[i] + [a for a in aborts if a["iteration"] == i] if col == "b2_ok" else groups[i], col)
                                       for _, col in runfigures.REQUIREMENTS] for i in present]))

    if other_runs is not None:
        print(f"\n## V1: downtime at {size} against {other_size}\n")
        print(f"Median of the downtime (s); met when the median at the larger size is at most {fmt(V1_LIMIT_S)} s above the one at the smaller.\n")
        lines = []
        for i in present:
            a = median(groups[i], "downtime_s")
            b = median([r for r in other_runs if r["iteration"] == i and not r["aborted"]], "downtime_s")
            diff = None if a is None or b is None else a - b
            big, small = (a, b) if size == "10gb" else (b, a)
            verdict = "-" if a is None or b is None else ("met" if big - small <= V1_LIMIT_S else "not met")
            lines.append([NAMES[i], fmt(a), fmt(b), fmt(diff), verdict])
        print(table(["Iteration", f"Downtime {size} (s)", f"Downtime {other_size} (s)", "Difference (s)", "V1"], lines))

    print("\n## Downtime and switch (V2)\n")
    print("Downtime = sum of the windows in which writes fail (a window opens with a failed write and closes with the next successful one; "
          "a timeout of the client counts as failed). The span from the first to the last failed write for comparison. Failed writes outside "
          f"the switch: before its start or after its end (± {fmt(runfigures.WINDOW_TOLERANCE_S)} s). Median (minimum to maximum).\n")
    print(table(["Iteration", "Copy (s)", "Ongoing replication (s)", "Downtime (s)", "Windows", "First to last failed write (s)",
                 "Freeze to switch (s)", "Switch (s)", "Failed writes", "Outside the switch", "503 / timeout / other"], [
        [NAMES[i], span(groups[i], "copy_s"), span(groups[i], "ongoing_s"), span(groups[i], "downtime_s"), span(groups[i], "downtime_windows", 0),
         span(groups[i], "first_to_last_failed_write_s"), span(groups[i], "freeze_to_switch_s"), span(groups[i], "switch_s"),
         span(groups[i], "failed_writes", 0), total(groups[i], "failed_writes_outside_switch"),
         f"{total(groups[i], 'errors_503')} / {total(groups[i], 'errors_timeout')} / {total(groups[i], 'errors_other')}"] for i in present]))

    print("\n## Consistency (K1 to K5)\n")
    print("Consistency check of the administration service on the target in the snapshot exported at the end of the migration (I3b without the "
          "keys of target_writes). K3: every acknowledged write (created messages) looked up in the target. Sums over the runs; K4 mid and "
          "end the largest value of a run.\n")
    print(table(["Iteration", "Check ok", "Tables deviating", "Row counts / missing / additional keys", "Checksums different",
                 "FK violations", "Sequences behind", "Excluded keys", "K3 acknowledged / found / missing / dup. / diff.", "K4 mid / end (max)",
                 "Failed writes after the switch"], [
        [NAMES[i], f"{sum(1 for r in groups[i] if r.get('consistency_result') == 'ok')}/{sum(1 for r in groups[i] if r.get('consistency_result'))}",
         total(groups[i], "tables_deviating"),
         f"{total(groups[i], 'row_count_differences')} / {total(groups[i], 'missing_keys')} / {total(groups[i], 'additional_keys')}",
         total(groups[i], "checksum_differences"), total(groups[i], "fk_violations"), total(groups[i], "sequences_behind"),
         total(groups[i], "excluded_keys"),
         " / ".join(total(groups[i], n) for n in ("acknowledged_writes", "found", "missing", "duplicated", "different")),
         f"{worst(groups[i], 'k4_fk_mid')} / {worst(groups[i], 'k4_fk_end')}", total(groups[i], "failed_writes_after_switch")]
        for i in present]))

    print("\n## Lag and WAL (P2, B1, B3)\n")
    print(f"Lag in time from the probe (one row per second in migration.marker, arrival − creation): the largest value in the copy and in the "
          f"ongoing replication, its p95 there, and after how many seconds of ongoing replication it was below "
          f"{fmt(runfigures.P2_LIMIT_MS / 1000)} s for good. Catch-up: freeze to lag_null. WAL held back: the largest value of wal.csv, "
          f"also as a share of the free storage of the source at the start. Gaps: the largest interval between two probes / two samples.\n")
    third_rows = [i for i in present if i != "i0"]
    print(table(["Iteration", "Lag max copy (s)", "Lag max ongoing (s)", "Lag p95 ongoing (s)", "Below 5 s after (s)", "Catch-up (s)",
                 "WAL held back (MiB)", "of the free storage (%)", "Gaps probe / WAL (s)"], [
        [NAMES[i], span(groups[i], "lag_max_copy_ms", 1, 1e-3), span(groups[i], "lag_max_ongoing_ms", 2, 1e-3),
         span(groups[i], "lag_p95_ongoing_ms", 2, 1e-3), span(groups[i], "p2_below_after_s"), span(groups[i], "freeze_to_lag_null_s"),
         span(groups[i], "max_held_back_bytes", 0, 1 / 1048576), span(groups[i], "held_back_pct_of_free", 2),
         f"{worst(groups[i], 'probe_max_gap_s')} / {worst(groups[i], 'wal_max_gap_s')}"] for i in third_rows]))

    print("\n## What the application sees (V3, P1)\n")
    print("Median over the runs. Phases: before = the load before the migration (without the setup of the script), copy, ongoing = ongoing "
          "replication, switch, after = operation on the target until the load stops (the consistency check runs after it). Response times of "
          "the successful requests (reads and writes), nearest rank. P1 compares the copy and the ongoing replication with the phase before.\n")
    print(table(["Iteration", "Reads ok (%)"] + [f"p50 / p95 / p99 {p} (ms)" for p in PHASES], [
        [NAMES[i], span(groups[i], "read_availability_pct", 3)]
        + [" / ".join(fmt(median(groups[i], f"all_p{q}_{p}_ms")) for q in (50, 95, 99)) for p in PHASES] for i in present]))
    print()
    print(table(["Iteration"] + [f"Throughput {p} (ok/s)" for p in PHASES] + ["p95 copy / before", "Throughput copy / before",
                                                                                 "p95 ongoing / before", "Throughput ongoing / before"], [
        [NAMES[i]] + [fmt(median(groups[i], f"throughput_{p}_per_s"), 2) for p in PHASES]
        + [span(groups[i], n, 2) for n in ("p95_ratio_copy", "throughput_ratio_copy", "p95_ratio_ongoing", "throughput_ratio_ongoing")]
        for i in present]))
    print()
    print(table(["Iteration"] + [f"Write p95 {p} (ms)" for p in PHASES], [
        [NAMES[i]] + [fmt(median(groups[i], f"write_p95_{p}_ms")) for p in PHASES] for i in present]))

    third = [i for i in ("i3a", "i3b") if groups[i]]
    if third:
        print("\n## Iteration 3: what the cutover costs (and R2 in I3b)\n")
        print("Events the consumer skipped before the start marker, rows the application wrote on the target (target_writes), events skipped "
              "because the target wins or because they violate a constraint, mailboxes whose counters are not the sum of their messages, "
              "the lag of the consumer at the flip, and in I3b the drop of the triggers at the end of the cutover: the time in the database "
              "(lock waits included) and the time from lag_null to trigger_entfernt (script included). Sums, the times as median (min to max).\n")
        print(table(["Iteration", "Skipped before start", "Rows in target_writes", "Skipped: target wins", "Skipped: violation",
                     "Counters off (source / target)", "Lag at the flip (ms)", "Drop of the triggers (ms)", "lag_null to trigger_entfernt (s)"], [
            [NAMES[i], total(groups[i], "skipped_before_start"), total(groups[i], "target_writes_rows"),
             total(groups[i], "skipped_target_writes"), total(groups[i], "skipped_violations"),
             f"{total(groups[i], 'counter_deviations_source')} / {total(groups[i], 'counter_deviations_target')}",
             span(groups[i], "lag_at_flip_ms", 0), span(groups[i], "trigger_drop_ms", 0), span(groups[i], "cutover_end_after_lag_null_s")]
            for i in third]))

    if aborts:
        print("\n## Abort runs (B2)\n")
        print("The migration is aborted after the ongoing replication, before the freeze. B2: no failed write and no slot on the source "
              "afterwards. K3 is checked in the source.\n")
        print(table(["Iteration", "Runs", "Failed writes", "Slots afterwards", "K3 missing / dup. / diff.", "B2"], [
            [NAMES[i], len(rows), total(rows, "failed_writes"), total(rows, "slots_after_abort"),
             " / ".join(total(rows, n) for n in ("missing", "duplicated", "different")), met(rows, "b2_ok")]
            for i in ITERATIONS for rows in [[a for a in aborts if a["iteration"] == i]] if rows]))


NUMERIC_SKIP = {"iteration", "run_dir", "series", "version", "size", "data_seed", "load_seed", "tool_migration_commit", "postgresql_source",
                "postgresql_target", "consistency_result"}


def write_csv(runs, runs_csv, stats_csv, box_csv=None, metric=None):
    names = []
    for r in runs:
        for k in r:
            if k not in names:
                names.append(k)
    order = lambda r: (ITERATIONS.index(r["iteration"]) if r["iteration"] in ITERATIONS else 99, r["aborted"], r["load_seed"])
    if runs_csv:
        with open(runs_csv, "w", newline="") as f:
            writer = csv.writer(f)
            writer.writerow(names)
            for r in sorted(runs, key=order):
                writer.writerow(["" if r.get(n) is None else (int(r[n]) if isinstance(r[n], bool) else r[n]) for n in names])
    numeric = [n for n in names if n not in NUMERIC_SKIP]
    if stats_csv:
        with open(stats_csv, "w", newline="") as f:
            writer = csv.writer(f)
            writer.writerow(["iteration", "metric", "n", "median", "min", "max", "q1", "q3"])
            for i in ITERATIONS:
                rows = [r for r in runs if r["iteration"] == i and not r["aborted"]]
                for name in numeric:
                    s = stats(column(rows, name))
                    if s:
                        writer.writerow([i, name, s["n"], s["median"], s["min"], s["max"], s["q1"], s["q3"]])
    if box_csv:
        with open(box_csv, "w", newline="") as f:
            writer = csv.writer(f)
            writer.writerow(["index", "iteration", "label", "n", "min", "q1", "median", "q3", "max"])
            index = 0
            for i in ITERATIONS:
                s = stats(column([r for r in runs if r["iteration"] == i and not r["aborted"]], metric))
                if s:
                    writer.writerow([index, i, i.upper().replace("I3A", "I3a").replace("I3B", "I3b"), s["n"], s["min"], s["q1"], s["median"], s["q3"], s["max"]])
                    index += 1
    return numeric


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--results", default=os.environ.get("RESULTS_DIR", "results"), help="directory with the series-* directories")
    parser.add_argument("--size", default="10gb")
    parser.add_argument("--compare-size", help="the other size for V1 (e.g. 1gb)")
    parser.add_argument("--series", nargs="*", help="only these series directories (their size is not checked)")
    parser.add_argument("--all", action="store_true", help="every run, also when a later series repeated the same round")
    parser.add_argument("--runs-csv")
    parser.add_argument("--stats-csv", help="one line per iteration and metric: n, median, min, max and the quartiles q1 and q3")
    parser.add_argument("--box-csv", help="one line per iteration for the metric of --metric, in the order of the iterations, for a box plot")
    parser.add_argument("--metric", default="downtime_s", help="the figure for --box-csv (default: the downtime)")
    args = parser.parse_args()
    results = Path(args.results)
    if not results.is_dir():
        sys.exit(f"{results} is not a directory (--results or RESULTS_DIR)")
    runs = load(results, args.size, set(args.series or []), args.all)
    if not runs:
        sys.exit("no runs found")
    other = load(results, args.compare_size, set(), args.all) if args.compare_size else None
    report(runs, args.size, other, args.compare_size)
    numeric = write_csv(runs, args.runs_csv, args.stats_csv)
    if args.box_csv:
        if args.metric not in numeric:
            sys.exit(f"unknown metric {args.metric}, one of: {', '.join(numeric)}")
        write_csv(runs, None, None, args.box_csv, args.metric)


main()
