#!/usr/bin/env bash
# One run of the experiment: load through the router, a migration in the middle, results.
#
#   run-experiment.sh ITERATION [--rate N] [--before SECONDS] [--after SECONDS] [--load-seed N] [--abort-at after_hold]
#
#   ITERATION  i0 (dump and restore), i1 (native logical replication) or i2 (Debezium, Kafka, JDBC sink) or i3a (Debezium, Kafka, own consumer, write freeze)
#              or i3b (the same, the cutover without a write freeze)
#   --rate     requests per second of the load generator (default 20)
#   --before   seconds of load before the migration starts (default 120)
#   --after    seconds of load after the switch (default 120)
#   --load-seed  random seed of the load generator: which users and operations, in which order (default 1)
#   --abort-at   after_hold: the migration (I1 to I3) is aborted after the ongoing replication, before the freeze (B2)
#
# What it does:
#   1. starts a load run in the administration service, its target is the router; records the setup (lauf.json)
#   2. waits, then runs the migration script of the iteration with the id of the load run, in the background
#      (the script puts the phases into events.csv of the run and switches the router)
#   3. when the script says that the migration is done: --after seconds of load, then the load stops; only then the script runs
#      the consistency check, so that the check is not measured as operation on the target
#   4. verifies that every acknowledged write is in the target (K3; in the source after an abort)
#   5. collects requests.csv, events.csv, the summary and the verification in results/<run>/, also when the run fails
#
# The data of the run is the one that is in the source: seed it before (administration service).
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
. "$here/lib/common.sh"

need az curl jq kubectl psql
pg_token_refresh

iteration="${1:-}"
[ -n "$iteration" ] || die "usage: $0 i0|i1|i2|i3a|i3b [--rate N] [--before S] [--after S]"
shift
case "$iteration" in
  i0) script="$here/i0-dump-restore.sh" ;;
  i1) script="$here/i1-logical-replication.sh" ;;
  i2) script="$here/i2-debezium-jdbc-sink.sh" ;;
  i3a) script="$here/i3a-debezium-consumer.sh" ;;
  i3b) script="$here/i3b-debezium-consumer.sh" ;;
  *) die "unknown iteration '$iteration' (i0, i1, i2, i3a, i3b)" ;;
esac

rate=20
before=120
after=120
load_seed=1
abort_at=""
while [ $# -gt 0 ]; do
  case "$1" in
    --rate) rate="$2"; shift 2 ;;
    --before) before="$2"; shift 2 ;;
    --after) after="$2"; shift 2 ;;
    --load-seed) load_seed="$2"; shift 2 ;;
    --abort-at) abort_at="$2"; shift 2 ;;
    *) die "unknown option $1" ;;
  esac
done

# Load before anything is recorded: the services and the databases warm up after the reset and the seed (with 30 s the phase before the
# migration had a p95 2 to 4 times the one of the copy, cold caches, which made the baseline of P1 too high).
warmup="${WARMUP_SECONDS:-120}"
# Generous: the migration decides when the run ends, the load run is stopped by this script.
# The administration service accepts at most 6 hours.
duration=$((5 * 3600))

[ "$(router_active)" = "source" ] || die "the router does not point to the source (switch it back first)"

# --- 1. Load -------------------------------------------------------------------------------------
log "starting the load: $rate requests/s through $ROUTER_URL"
run_json="$(api POST "$ADMIN_URL/load-runs" "$(jq -nc \
  --arg base "$ROUTER_URL" --argjson rate "$rate" --arg d "PT${duration}S" --arg w "PT${warmup}S" \
  --arg desc "$iteration, rate $rate/s, load seed $load_seed" --argjson seed "$load_seed" \
  '{baseUrl:$base, description:$desc, scenario:{arrivalRatePerSecond:$rate, duration:$d, warmup:$w, seed:$seed}}')")"
run="$(printf '%s' "$run_json" | jq -r .id)"
log "load run $run"

out="$RESULTS_DIR/$(date -u +%Y%m%dT%H%M%SZ)-$iteration-$run"
mkdir -p "$out"
# The scripts of the iterations write their own measurements here (i1: replikation.csv).
export RUN_OUT="$out"
# run-series.sh asks where the results of this run are.
[ -z "${RUN_DIR_FILE:-}" ] || printf '%s' "$out" >"$RUN_DIR_FILE"

load_stopped=""
stop_load() {
  [ -z "$load_stopped" ] || return 0
  api DELETE "$ADMIN_URL/load-runs/$run" >/dev/null 2>&1 || true
  wait_status "$ADMIN_URL/load-runs/$run" .status '^(stopped|completed|failed)$' 300 >/dev/null || true
  load_stopped=1
}

# The files of the load run, also of a run that failed (B2, B3: what the clients saw until the end).
collect_results() {
  api GET "$ADMIN_URL/load-runs/$run" | jq . >"$out/run.json" || true
  api GET "$ADMIN_URL/load-runs/$run/requests.csv" >"$out/anfragen.csv" || true
  api GET "$ADMIN_URL/load-runs/$run/events.csv" >"$out/ereignisse.csv" || true
}

collected=""
cleanup() {
  local code=$?
  [ -z "$collected" ] || return 0
  # Whatever happens, the load does not run on, and what it measured is kept. A migration script that still waits for the end of the load
  # goes on with its checks and its cleanup.
  stop_load
  [ -z "${LOAD_DONE_FILE:-}" ] || : >"$LOAD_DONE_FILE"
  collect_results
  [ "$code" -eq 0 ] || log "the run failed (exit $code); the files of the load run are in $out"
}
trap cleanup EXIT

# The setup of the run (chapter 3 of the thesis: versions and configuration; B1: the free storage of the source at the start). Best effort:
# a value that cannot be read (a short loss of the connection of this computer, 27.11.2026) stays empty and the run goes on.
record_setup() {
  local images free size_src size_tgt pg_src pg_tgt
  images="$(for ctx in "$SRC_CONTEXT" "$TGT_CONTEXT"; do
      kubectl --context "$ctx" get deploy -A -o json 2>/dev/null \
        | jq -c --arg ctx "$ctx" '[.items[] | select(.metadata.namespace | test("^(kube-|gateway|envoy|cert-manager|argocd|tailscale)") | not)
            | {cluster: $ctx, namespace: .metadata.namespace, name: .metadata.name, images: [.spec.template.spec.containers[].image]}]'
    done | jq -sc 'add // []')" || images="[]"
  [ -n "$images" ] || images="[]"
  free="$(server_storage_free source)" || free=""
  size_src="$(src_admin_sql "select pg_database_size(current_database())")" || size_src=""
  size_tgt="$(tgt_admin_sql "select pg_database_size(current_database())")" || size_tgt=""
  pg_src="$(src_admin_sql "show server_version")" || pg_src=""
  pg_tgt="$(tgt_admin_sql "show server_version")" || pg_tgt=""
  jq -n --arg iteration "$iteration" --arg run "$run" --argjson rate "$rate" --argjson before "$before" --argjson after "$after" \
    --argjson load_seed "$load_seed" --arg abort_at "$abort_at" --arg hold "${HOLD_SECONDS:-120}" --arg warmup "$warmup" \
    --arg commit "$(git -C "$here" rev-parse HEAD)" --arg dirty "$(git -C "$here" diff --quiet HEAD && echo no || echo yes)" \
    --arg pg_src "$pg_src" --arg pg_tgt "$pg_tgt" \
    --arg free "$free" --arg size_src "$size_src" --arg size_tgt "$size_tgt" --argjson images "$images" \
    '{iteration: $iteration, load_run: $run, rate_per_s: $rate, before_s: $before, after_s: $after, load_seed: $load_seed,
      hold_s: ($hold | tonumber), warmup_s: ($warmup | tonumber), abort_at: $abort_at, tool_migration_commit: $commit, uncommitted_changes: $dirty,
      postgresql: {source: (if $pg_src == "" then null else $pg_src end), target: (if $pg_tgt == "" then null else $pg_tgt end)},
      source_free_storage_bytes_at_start: ($free | tonumber? // null),
      database_bytes_at_start: {source: ($size_src | tonumber? // null), target: ($size_tgt | tonumber? // null)},
      deployments: $images}' >"$out/lauf.json"
  log "setup recorded: PostgreSQL $(jq -r '.postgresql.source // "?"' "$out/lauf.json"), free storage of the source $(jq -r '(.source_free_storage_bytes_at_start // 0) / 1073741824 | floor' "$out/lauf.json") GiB, data $(jq -r '(.database_bytes_at_start.source // 0) / 1e9 * 100 | round / 100' "$out/lauf.json") GB"
}

wait_status "$ADMIN_URL/load-runs/$run" .status '^running$' 300 >/dev/null
event "$run" lauf_start "$iteration"
record_setup || log "WARNING: the setup of the run could not be recorded completely (lauf.json)"

log "load before the migration: $before s"
sleep "$before"

# --- 2. Migration, in the background -------------------------------------------------------------
# The script says when the migration is done (MIGRATION_DONE_FILE) and waits for the end of the load (LOAD_DONE_FILE) before its checks.
export MIGRATION_DONE_FILE="$out/.migration-done" LOAD_DONE_FILE="$out/.load-stopped" ABORT_AT="$abort_at"
("$script" "$run" 2>&1 | tee "$out/migration.log") &
migration=$!
while [ ! -e "$MIGRATION_DONE_FILE" ]; do
  if ! kill -0 "$migration" 2>/dev/null; then
    if wait "$migration"; then die "the migration script ended without saying that it is done"; fi
    die "the migration failed (see migration.log)"
  fi
  sleep 1
done

# --- 3. Load after the switch (or after the abort), end ------------------------------------------------
log "load after the migration: $after s"
sleep "$after"
event "$run" lauf_ende "$iteration"
stop_load
: >"$LOAD_DONE_FILE"
migration_code=0
wait "$migration" || migration_code=$?
[ "$migration_code" -eq 0 ] || die "the migration script failed after the switch (its checks or the cleanup, see migration.log)"

# --- 4. Verification (K3) -------------------------------------------------------------------------
verify_in="$TGT_ALIAS"
if [ -e "$out/abgebrochen" ]; then
  # After an abort the source stays leading: every acknowledged write must be there (B2).
  verify_in="$SRC_ALIAS"
  note slots_nach_abbruch "$(src_admin_sql "select count(*) from pg_replication_slots")"
fi
log "verifying the acknowledged writes in $verify_in (K3)"
api POST "$ADMIN_URL/load-runs/$run/verifications" \
  "$(jq -nc --arg a "$verify_in" '{database:$a}')" | tee "$out/verification.json" | jq -c .

# --- 5. Results ----------------------------------------------------------------------------------
collect_results
collected=1
rm -f "$MIGRATION_DONE_FILE" "$LOAD_DONE_FILE"

log "results in $out"
jq -c '.summary' "$out/run.json"
