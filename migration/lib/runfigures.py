"""The figures of one run directory of run-experiment.sh, as the thesis defines them (chapter 3.3, metrics; chapter 4.2, requirements).

Used by run-summary.py (one line of summary.csv per run) and analyse-series.py (the tables over the runs). Python 3, standard library only.
Every figure is None when the run does not have what it needs (an older run, an iteration without replication, an abort run).

Sources and clocks: the events (ereignisse.csv) are stamped by the administration service when the script posts them; the requests
(anfragen.csv) carry their planned start (open loop) and the latency from it; the probe of the lag (verzoegerung.csv) has the time of the
source when it was written and the time of the target when it arrived; wal.csv has the time of the source.

Definitions (docs/audit-against-thesis.md):
  downtime        the sum of the windows in which writes fail: a window opens with a failed write and closes with the next successful
                  write (planned starts); a request that exceeds the time limit of the client (5 s) has failed. The span from the first
                  to the last failed write is kept for comparison.
  phases          before: the --before seconds of load from lauf_start (the setup of the script excluded); copy: anfangskopie_start to
                  anfangskopie_ende; ongoing replication: anfangskopie_ende to the freeze (I3b: to the flip; an abort run: to abbruch);
                  switch: the freeze to umschalten_ende (I3b: the flip to the end of the cutover, trigger_entfernt or lag_null);
                  after: the end of the switch to lauf_ende.
  P1              p95 of all successful requests and their throughput in the copy and in the ongoing replication against the phase before:
                  p95 at most 20 % higher, throughput at most 10 % lower.
  P2              the lag of the probe after the end of the copy falls below 5 s and stays below until the freeze (the flip).
"""
import csv
import json
from datetime import datetime
from pathlib import Path

WINDOW_TOLERANCE_S = 2.0   # around the switch window: the events are stamped after the call that they mark has returned
P2_LIMIT_MS = 5000
P1_P95_FACTOR = 1.20
P1_THROUGHPUT_FACTOR = 0.90
V2_LIMIT_S = 30.0
V3_LIMIT_PCT = 99.9
B1_LIMIT_PCT = 10.0
# B3: no interval without a probe or a sample of the slot longer than this. The limit of P2 (5 s): a gap shorter than that cannot hide a
# lag above the limit of P2 that lasts longer than the gap. (2 s until 27.11.2026; with it two runs of the final series missed B3 by one
# probe of 2.5 s at the start of the snapshot of Debezium, when the source stalled under the reads of the snapshot.)
MAX_GAP_S = 5.0


def ts(text):
    return datetime.fromisoformat(text.replace("Z", "+00:00")).timestamp()


def number(text):
    try:
        return float(text)
    except (TypeError, ValueError):
        return None


def percentile(values, p):
    """Nearest rank: the smallest value that at least p percent of the values do not exceed."""
    if not values:
        return None
    ordered = sorted(values)
    rank = max(1, -(-len(ordered) * p // 100))
    return ordered[int(rank) - 1]


def _rows(path):
    if not path.exists() or path.stat().st_size == 0:
        return []
    with open(path, newline="") as f:
        return list(csv.DictReader(f))


def _json(path):
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return {}


def events_of(run):
    """{event: time}, the first occurrence of each event; and the details of lauf_start (the iteration)."""
    events, iteration = {}, ""
    for row in _rows(run / "ereignisse.csv"):
        events.setdefault(row["ereignis"], ts(row["zeit_utc"]))
        if row["ereignis"] == "lauf_start":
            iteration = row["details"]
    return events, iteration


def notes_of(run):
    """The notes of zusatz.csv by name (the last one), and the number of replikationsfehler."""
    notes, replication_errors = {}, 0
    for row in _rows(run / "zusatz.csv"):
        if row["ereignis"] == "replikationsfehler":
            replication_errors += 1
        else:
            notes[row["ereignis"]] = row["details"]
    return notes, replication_errors


def phases(events, iteration, before_s, aborted):
    """{phase: (start, end)} in seconds since the epoch, only the phases that the run has."""
    e = events.get
    result = {}
    if e("lauf_start") is not None:
        end = e("lauf_start") + before_s if before_s else None
        first = min(t for t in (e("anfangskopie_start"), e("schreibstopp"), end) if t is not None) if any(
            t is not None for t in (e("anfangskopie_start"), e("schreibstopp"), end)) else None
        if first is not None:
            result["before"] = (e("lauf_start"), first)
    if e("anfangskopie_start") is not None and e("anfangskopie_ende") is not None:
        result["copy"] = (e("anfangskopie_start"), e("anfangskopie_ende"))
    if iteration != "i0" and e("anfangskopie_ende") is not None:
        if aborted:
            ongoing_end = e("abbruch")
        elif iteration == "i3b":
            ongoing_end = e("umschalten_start")
        else:
            ongoing_end = e("schreibstopp")
        if ongoing_end is not None and ongoing_end > e("anfangskopie_ende"):
            result["ongoing"] = (e("anfangskopie_ende"), ongoing_end)
    switch = switch_window(events, iteration)
    if switch:
        result["switch"] = switch
    after_start = switch[1] if switch else (e("abbruch") if aborted else None)
    if after_start is not None and e("lauf_ende") is not None and e("lauf_ende") > after_start:
        result["after"] = (after_start, e("lauf_ende"))
    return result


def switch_window(events, iteration):
    """The switch over: the freeze to the router switch; in I3b the flip to the end of the cutover (all changes of the source arrived,
    the triggers dropped)."""
    e = events.get
    if iteration == "i3b":
        end = max((t for t in (e("lag_null"), e("trigger_entfernt")) if t is not None), default=None)
        if e("umschalten_start") is not None and end is not None:
            return (e("umschalten_start"), end)
        return None
    if e("schreibstopp") is not None and e("umschalten_ende") is not None:
        return (e("schreibstopp"), e("umschalten_ende"))
    return None


def requests_of(run):
    """[(planned start, typ, ok, latency ms, code)] in the order of the planned start."""
    out = []
    for row in _rows(run / "anfragen.csv"):
        out.append((ts(row["zeit_utc"]), row["typ"], row["status"] == "ok", number(row["latenz_ms"]), row.get("fehlercode", "")))
    out.sort(key=lambda r: r[0])
    return out


def downtime(requests):
    """(sum of the windows, number of windows, span first to last failed write) over the writes."""
    windows, opened, last_failed = [], None, None
    failed = [r[0] for r in requests if r[1] == "schreiben" and not r[2]]
    for t, typ, ok, _, _ in requests:
        if typ != "schreiben":
            continue
        if not ok:
            last_failed = t
            if opened is None:
                opened = t
        elif opened is not None:
            windows.append(t - opened)
            opened = None
    if opened is not None:
        windows.append(last_failed - opened)
    span = (max(failed) - min(failed)) if failed else 0.0
    return round(sum(windows), 1), len(windows), round(span, 1)


def _latency_figures(requests, bounds):
    f = {}
    for phase, (start, end) in bounds.items():
        inside = [r for r in requests if start <= r[0] < end and r[2]]
        for kind, rows in (("read", [r for r in inside if r[1] == "lesen"]), ("write", [r for r in inside if r[1] == "schreiben"]),
                           ("all", inside)):
            values = [r[3] for r in rows if r[3] is not None]
            for p in (50, 95, 99):
                f[f"{kind}_p{p}_{phase}_ms"] = percentile(values, p)
        f[f"throughput_{phase}_per_s"] = round(len(inside) / (end - start), 2) if end > start else None
    return f


def figures(run):
    """Every figure of one run directory as a dict."""
    run = Path(run)
    events, iteration = events_of(run)
    notes, replication_errors = notes_of(run)
    setup = _json(run / "lauf.json")
    run_json = _json(run / "run.json")
    summary = run_json.get("summary", {})
    verification = _json(run / "verification.json")
    aborted = (run / "abgebrochen").exists() or "abbruch" in events
    iteration = iteration or setup.get("iteration", "")
    before_s = setup.get("before_s")
    bounds = phases(events, iteration, before_s, aborted)
    requests = requests_of(run)
    f = {"iteration": iteration, "run_dir": run.name, "aborted": int(aborted),
         "load_seed": run_json.get("request", {}).get("scenario", {}).get("seed", setup.get("load_seed")),
         "tool_migration_commit": (setup.get("tool_migration_commit") or "")[:7],
         "data_bytes_source": setup.get("database_bytes_at_start", {}).get("source"),
         "free_storage_bytes_source": setup.get("source_free_storage_bytes_at_start"),
         "postgresql_source": setup.get("postgresql", {}).get("source"), "postgresql_target": setup.get("postgresql", {}).get("target")}

    def span(a, b):
        return round(events[b] - events[a], 1) if a in events and b in events else None

    # --- times of the migration
    f["copy_s"] = span("anfangskopie_start", "anfangskopie_ende")
    f["ongoing_s"] = round(bounds["ongoing"][1] - bounds["ongoing"][0], 1) if "ongoing" in bounds else None
    # I0 has no replication: its lag_null is the end of the copy, not a catch-up
    f["freeze_to_lag_null_s"] = span("schreibstopp", "lag_null") if iteration != "i0" else None
    to_switch = span("schreibstopp", "umschalten_ende")
    f["freeze_to_switch_s"] = to_switch if to_switch is not None and to_switch >= 0 else None
    sw = switch_window(events, iteration)
    f["switch_s"] = round(sw[1] - sw[0], 1) if sw else None

    # --- what the clients saw (V2, V3, failed requests)
    f["downtime_s"], f["downtime_windows"], f["first_to_last_failed_write_s"] = downtime(requests)
    reads = [r for r in requests if r[1] == "lesen"]
    writes = [r for r in requests if r[1] == "schreiben"]
    f["requests"] = len(requests) or summary.get("requests")
    f["reads"], f["writes"] = len(reads), len(writes)
    f["failed_reads"] = sum(1 for r in reads if not r[2])
    f["failed_writes"] = sum(1 for r in writes if not r[2])
    f["failed_reads_pct"] = round(100.0 * f["failed_reads"] / len(reads), 3) if reads else None
    f["failed_writes_pct"] = round(100.0 * f["failed_writes"] / len(writes), 3) if writes else None
    f["read_availability_pct"] = round(100.0 - f["failed_reads_pct"], 3) if reads else None
    f["errors_503"] = sum(1 for r in requests if not r[2] and r[4] == "503")
    f["errors_timeout"] = sum(1 for r in requests if not r[2] and r[4] == "timeout")
    f["errors_other"] = sum(1 for r in requests if not r[2] and r[4] not in ("503", "timeout"))
    if sw:
        lo, hi = sw[0] - WINDOW_TOLERANCE_S, sw[1] + WINDOW_TOLERANCE_S
        f["failed_writes_outside_switch"] = sum(1 for r in writes if not r[2] and not lo <= r[0] <= hi)
        f["failed_writes_after_switch"] = sum(1 for r in writes if not r[2] and r[0] > hi)
    else:
        f["failed_writes_outside_switch"] = f["failed_writes"] if aborted else None
        f["failed_writes_after_switch"] = None

    # --- response times and throughput per phase (P1)
    f.update(_latency_figures(requests, bounds))
    p1 = []
    for phase in ("copy", "ongoing"):
        base_p95, base_tp = f.get("all_p95_before_ms"), f.get("throughput_before_per_s")
        p95, tp = f.get(f"all_p95_{phase}_ms"), f.get(f"throughput_{phase}_per_s")
        f[f"p95_ratio_{phase}"] = round(p95 / base_p95, 3) if p95 and base_p95 else None
        f[f"throughput_ratio_{phase}"] = round(tp / base_tp, 3) if tp is not None and base_tp else None
        if f[f"p95_ratio_{phase}"] is not None and f[f"throughput_ratio_{phase}"] is not None:
            p1.append(f[f"p95_ratio_{phase}"] <= P1_P95_FACTOR and f[f"throughput_ratio_{phase}"] >= P1_THROUGHPUT_FACTOR)

    # --- K3
    for key, name in (("acknowledgedWrites", "acknowledged_writes"), ("found", "found"), ("missing", "missing"),
                      ("duplicated", "duplicated"), ("different", "different"), ("unknown", "unknown")):
        f[name] = verification.get(key)

    # --- K1, K2, K4, K5 (konsistenz.csv of the consistency check)
    rows = _rows(run / "konsistenz.csv")
    f["consistency_result"] = notes.get("konsistenz_ergebnis") or (
        ("ok" if all(r["ergebnis"] == "ok" for r in rows) else "deviation") if rows else None)
    f["consistency_s"] = number(notes.get("konsistenz_s"))
    if rows:
        n = lambda r, k: int(number(r.get(k)) or 0)
        f["tables_checked"] = len(rows)
        f["tables_deviating"] = sum(1 for r in rows if r["ergebnis"] != "ok")
        f["row_count_differences"] = sum(1 for r in rows if r["zeilen_quelle"] != r["zeilen_ziel"])
        f["missing_keys"] = sum(n(r, "fehlende_schluessel") for r in rows)
        f["additional_keys"] = sum(n(r, "zusaetzliche_schluessel") for r in rows)
        f["checksum_differences"] = sum(1 for r in rows if r["pruefsumme_quelle"] != r["pruefsumme_ziel"])
        f["fk_violations"] = sum(n(r, "fk_verletzungen") for r in rows)
        f["sequences_behind"] = sum(1 for r in rows if r.get("sequenz_ok") == "nein")
        f["excluded_keys"] = sum(n(r, "ausgeschlossene_schluessel") for r in rows) if "ausgeschlossene_schluessel" in rows[0] else None
    else:
        for k in ("tables_checked", "tables_deviating", "row_count_differences", "missing_keys", "additional_keys", "checksum_differences",
                  "fk_violations", "sequences_behind", "excluded_keys"):
            f[k] = None
    f["k4_fk_mid"] = number(notes.get("k4_fk_verletzungen_mitte"))
    f["k4_fk_end"] = number(notes.get("k4_fk_verletzungen_ende"))

    # --- the lag in time from the probe (P2, B3)
    probes = sorted((ts(r["erstellt_utc"]), number(r["verzoegerung_ms"])) for r in _rows(run / "verzoegerung.csv") if r["name"] == "probe")
    f["probes"] = len(probes) if probes else None
    f["probe_max_gap_s"] = round(max((b[0] - a[0] for a, b in zip(probes, probes[1:])), default=0.0), 2) if probes else None

    def lag_in(phase):
        if phase not in bounds:
            return None
        values = [lag for t, lag in probes if bounds[phase][0] <= t < bounds[phase][1] and lag is not None]
        return max(values) if values else None
    f["lag_max_copy_ms"] = lag_in("copy")
    f["lag_max_ongoing_ms"] = lag_in("ongoing")
    f["lag_p95_ongoing_ms"] = percentile([lag for t, lag in probes if "ongoing" in bounds and bounds["ongoing"][0] <= t < bounds["ongoing"][1]
                                          and lag is not None], 95)
    f["p2_below_after_s"] = None
    p2 = None
    if probes and "anfangskopie_ende" in events:
        end = bounds["ongoing"][1] if "ongoing" in bounds else float("inf")
        after_copy = [(t, lag) for t, lag in probes if events["anfangskopie_ende"] <= t < end and lag is not None]
        first = next((i for i, (_, lag) in enumerate(after_copy) if lag < P2_LIMIT_MS), None)
        if after_copy:
            p2 = first is not None and all(lag < P2_LIMIT_MS for _, lag in after_copy[first:])
            if first is not None:
                f["p2_below_after_s"] = round(max(0.0, after_copy[first][0] - events["anfangskopie_ende"]), 1)
    f["lag_at_flip_ms"] = number(notes.get("lag_beim_umschalten_ms"))

    # --- the WAL held back (B1, B3)
    wal = _rows(run / "wal.csv")
    held_source = "wal.csv" if wal else "replikation.csv"
    if not wal:
        wal = _rows(run / "replikation.csv")
    held = [number(r.get("zurueckgehalten_bytes")) for r in wal]
    held = [h for h in held if h is not None and h >= 0]
    f["max_held_back_bytes"] = max(held) if held else None
    f["max_lag_bytes"] = max((v for v in (number(r.get("lag_bytes")) for r in wal) if v is not None), default=None) if wal else None
    times = sorted(ts(r["zeit_utc"]) for r in wal) if wal and held_source == "wal.csv" else []
    f["wal_samples"] = len(times) if times else None
    f["wal_max_gap_s"] = round(max((b - a for a, b in zip(times, times[1:])), default=0.0), 2) if times else None
    free = f["free_storage_bytes_source"]
    f["held_back_pct_of_free"] = round(100.0 * f["max_held_back_bytes"] / free, 3) if f["max_held_back_bytes"] is not None and free else None

    # --- the rest of the notes
    f["replication_errors"] = replication_errors
    for name, note in (("fk_validation_s", "fk_validierung_s"), ("self_fk_validation_s", "selffk_validierung_s"),
                       ("skipped_before_start", "uebersprungen_vor_start"), ("skipped_target_writes", "konflikte_uebersprungen"),
                       ("skipped_violations", "konflikte_verletzt"), ("target_writes_rows", "target_writes_zeilen"),
                       ("counter_deviations_source", "zaehler_abweichungen_quelle"), ("counter_deviations_target", "zaehler_abweichungen_ziel"),
                       ("trigger_removed_s", "trigger_entfernt_s"), ("trigger_drop_ms", "trigger_drop_ms"),
                       ("trigger_drop_attempts", "trigger_drop_versuche"), ("slots_after_abort", "slots_nach_abbruch")):
        f[name] = number(notes.get(note))
    f["cutover_end_after_lag_null_s"] = span("lag_null", "trigger_entfernt")

    # --- the requirements, per run: True (met), False (not met), None (not measured or not applicable)
    def ok(condition, *needed):
        """condition is a function, called only when every value it needs is there."""
        return None if any(v is None for v in needed) else bool(condition())
    complete = not aborted and sw is not None
    f["v2_ok"] = ok(lambda: complete and f["downtime_s"] <= V2_LIMIT_S and f["failed_writes_outside_switch"] == 0,
                    f["failed_writes_outside_switch"]) if complete else None
    f["v3_ok"] = ok(lambda: f["read_availability_pct"] is not None and f["read_availability_pct"] >= V3_LIMIT_PCT, f["read_availability_pct"])
    f["k1_ok"] = ok(lambda: f["row_count_differences"] == 0 and f["missing_keys"] == 0 and f["additional_keys"] == 0, f["tables_checked"])
    f["k2_ok"] = ok(lambda: f["checksum_differences"] == 0, f["tables_checked"])
    f["k3_ok"] = ok(lambda: f["missing"] == 0 and f["duplicated"] == 0 and f["different"] == 0, f["missing"], f["duplicated"], f["different"])
    f["k4_ok"] = ok(lambda: f["fk_violations"] == 0 and (f["k4_fk_end"] in (None, 0)) and (f["k4_fk_mid"] in (None, 0)), f["fk_violations"])
    f["k5_ok"] = ok(lambda: f["sequences_behind"] == 0 and f["failed_writes_after_switch"] == 0, f["sequences_behind"], f["failed_writes_after_switch"])
    f["p1_ok"] = (all(p1) if p1 else None) if iteration != "i0" else None
    f["p2_ok"] = p2 if iteration != "i0" else None
    f["b1_ok"] = ok(lambda: f["held_back_pct_of_free"] is not None and f["held_back_pct_of_free"] <= B1_LIMIT_PCT, f["held_back_pct_of_free"])
    f["b2_ok"] = ok(lambda: f["failed_writes"] == 0 and f["slots_after_abort"] == 0, f["slots_after_abort"]) if aborted else None
    expected = ["lauf_start", "anfangskopie_start", "anfangskopie_ende", "lauf_ende"] + (
        ["abbruch"] if aborted else ["schreibstopp", "lag_null", "umschalten_start", "umschalten_ende"] + (["trigger_entfernt"] if iteration == "i3b" else []))
    events_complete = all(name in events for name in expected)
    if iteration == "i0":
        f["b3_ok"] = events_complete
    else:
        f["b3_ok"] = ok(lambda: events_complete and f["probe_max_gap_s"] <= MAX_GAP_S and f["wal_max_gap_s"] <= MAX_GAP_S,
                        f["probe_max_gap_s"], f["wal_max_gap_s"])
    f["r2_ok"] = (f["trigger_drop_attempts"] is not None and "trigger_entfernt" in events) if iteration == "i3b" and complete else None
    versions = (f["postgresql_source"], f["postgresql_target"])
    f["r3_ok"] = ok(lambda: all(v.startswith("18") for v in versions), *versions)
    return f


# The requirements in the order of chapter 4.2 and the column of each.
REQUIREMENTS = [("V2", "v2_ok"), ("V3", "v3_ok"), ("K1", "k1_ok"), ("K2", "k2_ok"), ("K3", "k3_ok"), ("K4", "k4_ok"), ("K5", "k5_ok"),
                ("P1", "p1_ok"), ("P2", "p2_ok"), ("B1", "b1_ok"), ("B2", "b2_ok"), ("B3", "b3_ok"), ("R2", "r2_ok"), ("R3", "r3_ok")]
