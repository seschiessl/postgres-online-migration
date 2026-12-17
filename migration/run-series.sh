#!/usr/bin/env bash
# A series of runs for the evaluation: every iteration N times, each run on a fresh, identical data set.
#
#   run-series.sh [--iterations "i0 i1"] [--runs 5] [--size 10gb|1gb] [--rate 20] [--before 120] [--after 120]
#                 [--data-seed 1] [--fixed-load-seed] [--first-round 1] [--i0-rounds N] [--abort-at after_hold]
#
# --i0-rounds N: I0 (dump and restore, the status quo of chapter 4.1, no iteration of the design) only in the first N rounds of the
# series (decision of 26.11.2026: once per size). --abort-at: every run is an abort run (B2, see run-experiment.sh).
#
# Seeds: the data is the same in every run (--data-seed, default 1), so that a difference between the runs and
# between the iterations is not a difference of the data. The load generator gets the number of the round as its
# seed (which users and operations, in which order), the same for all iterations of a round: the workload varies
# between the rounds and the iterations of a round are compared under the same workload. --fixed-load-seed keeps
# seed 1 in every run. --first-round N starts at round N (and runs --runs rounds from there): a run that failed is
# repeated with its own load seed, e.g. --iterations i1 --runs 1 --first-round 5 (the alternation of the order
# follows the number of the round).
#
# Per run: the baseline (router on the source, writes unfrozen, both databases reset), the same seed again (same
# profile, same random seed: the data of every run is identical), one run of run-experiment.sh, one line in
# summary.csv. The iterations alternate in order from round to round (i0 i1, i1 i0, ...), so that a drift of the
# environment (the state of the disk, the time of day) does not always hit the same one.
#
# It stops at the first error and leaves everything as it is (a frozen source, a replication that the script could
# not remove): look at the log before you start again. Everything goes to results/series-<time>/:
#   summary.csv   one line per run (lib/run-summary.py)
#   meta.txt      what was run, the version of this repository, the size of the servers
#   series.log    the output of the series
#   runs/         the directories of the runs (anfragen.csv, ereignisse.csv, replikation.csv, ...)
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
. "$here/lib/common.sh"

need az curl jq kubectl psql python3
pg_token_refresh

iterations="i0 i1"
runs=5
size=10gb
rate=20
before=120
after=120
data_seed=1
vary_load_seed=1
first_round=1
# The seed of 10 GB took 4 to 50 minutes in the final series (26.–27.11.2026), without a relation to the iteration; 60 minutes were too close.
: "${SEED_TIMEOUT:=7200}"
i0_rounds=""
abort_at=""
while [ $# -gt 0 ]; do
  case "$1" in
    --iterations) iterations="$2"; shift 2 ;;
    --runs) runs="$2"; shift 2 ;;
    --size) size="$2"; shift 2 ;;
    --rate) rate="$2"; shift 2 ;;
    --before) before="$2"; shift 2 ;;
    --after) after="$2"; shift 2 ;;
    --data-seed) data_seed="$2"; shift 2 ;;
    --fixed-load-seed) vary_load_seed=""; shift ;;
    --first-round) first_round="$2"; shift 2 ;;
    --i0-rounds) i0_rounds="$2"; shift 2 ;;
    --abort-at) abort_at="$2"; shift 2 ;;
    *) die "unknown option $1" ;;
  esac
done

# The data sets: users x messages per user (about 29 KB per message including the attachments).
case "$size" in
  1gb) users=1000; stop_bytes=1073741824 ;;
  10gb) users=7000; stop_bytes=10000000000 ;;
  *) die "unknown size '$size' (1gb, 10gb)" ;;
esac
seed_body="$(jq -nc --argjson u "$users" --argjson s "$stop_bytes" --argjson d "$data_seed" \
  '{database:"source", profile:{users:$u, meanMessagesPerUser:50}, seed:$d, stopAtSizeBytes:$s}')"

last_round=$((first_round + runs - 1))

series="$RESULTS_DIR/series-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$series/runs"
export RESULTS_DIR="$series/runs"
exec > >(tee -a "$series/series.log") 2>&1

{
  echo "start: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "iterations: $iterations, runs each: $runs${i0_rounds:+ (i0 in the first $i0_rounds)}, size: $size ($users users x 50 messages), rate: $rate/s, before/after: $before/$after s, hold: ${HOLD_SECONDS:-120} s${abort_at:+, abort at $abort_at}"
  if [ -n "$vary_load_seed" ]; then load_text="the number of the round ($first_round to $last_round)"; else load_text="1 in every run"; fi
  echo "seeds: data $data_seed in every run, load generator $load_text"
  echo "tool-migration: $(git -C "$here" rev-parse --short HEAD) $(git -C "$here" diff --quiet || echo '(uncommitted changes)')"
  echo "servers:"
  for side in source target; do
    IFS='|' read -r sid group server <<<"$(server_az "$side")"
    az postgres flexible-server show --subscription "$sid" -g "$group" -n "$server" \
      --query "join(' ', [name, sku.name, to_string(version), to_string(storage.storageSizeGb), storage.tier])" -o tsv | sed 's/^/  /'
  done
} >"$series/meta.txt"
python3 "$here/lib/run-summary.py" --header >"$series/summary.csv"

# --- Baseline and seed -------------------------------------------------------------------------------------------
baseline() {
  log "baseline: router to the source, writes on, databases reset"
  router_switch source
  write_freeze "$SRC_MAILBOX_URL" false
  api POST "$ADMIN_URL/resets" "$(jq -nc --arg a "$TGT_ALIAS" '{database:$a, confirm:("RESET " + $a)}')" >/dev/null
  api POST "$ADMIN_URL/resets" "$(jq -nc --arg a "$SRC_ALIAS" '{database:$a, confirm:("RESET " + $a)}')" >/dev/null
  [ "$(src_admin_sql 'select count(*) from pg_replication_slots')" = "0" ] || die "replication slots exist on the source"
}

seed() {
  local id status
  id="$(api POST "$ADMIN_URL/seed-runs" "$seed_body" | jq -r .id)"
  log "seeding $size (run $id)"
  status="$(wait_status "$ADMIN_URL/seed-runs/$id" .status '^(completed|failed|cancelled)$' "$SEED_TIMEOUT")"
  [ "$status" = "completed" ] || die "the seed run ended as '$status'"
  log "seeded: $(api GET "$ADMIN_URL/databases/$SRC_ALIAS/stats" | jq -r '(.sizeBytes / 1e9 * 100 | round / 100 | tostring) + " GB"')"
}

# --- The series ---------------------------------------------------------------------------------------------------
round=$((first_round - 1))
while [ "$round" -lt "$last_round" ]; do
  round=$((round + 1))
  order="$iterations"
  if [ $((round % 2)) -eq 0 ]; then
    # every second round in the opposite order
    order=""
    for it in $iterations; do order="$it $order"; done
  fi
  for it in $order; do
    if [ "$it" = "i0" ] && [ -n "$i0_rounds" ] && [ $((round - first_round + 1)) -gt "$i0_rounds" ]; then
      continue
    fi
    log "=== round $round of $last_round: $it ==="
    baseline
    seed
    dir_file="$(mktemp)"
    load_seed=1
    [ -z "$vary_load_seed" ] || load_seed="$round"
    abort_args=""
    [ -z "$abort_at" ] || abort_args="--abort-at $abort_at"
    # shellcheck disable=SC2086 # abort_args is empty or two words
    RUN_DIR_FILE="$dir_file" "$here/run-experiment.sh" "$it" --rate "$rate" --before "$before" --after "$after" --load-seed "$load_seed" $abort_args
    run_dir="$(cat "$dir_file")"
    rm -f "$dir_file"
    python3 "$here/lib/run-summary.py" "$run_dir" "$data_seed" | tee -a "$series/summary.csv"
  done
done

baseline
echo "end: $(date -u +%Y-%m-%dT%H:%M:%SZ)" >>"$series/meta.txt"
log "series finished: $series/summary.csv"
