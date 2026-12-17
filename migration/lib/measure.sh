#!/usr/bin/env bash
# What the scripts of I1 to I3 measure the same way, for the requirements of the thesis (docs/audit-against-thesis.md). Source it after
# lib/common.sh. Works with bash 3.2.
#
#   - The replication lag in time (P2, B3): a probe row in migration.marker of the source every second, from the start of the copy to the
#     freeze (to the flip in 3b). Every iteration carries it into migration.marker of the target like its data (the subscription, the
#     JDBC sink, the consumer), where arrived_at records its arrival. verzoegerung.csv of the run: one line per probe.
#   - The WAL that the slot holds back (B1), every second: wal.csv of the run.
#   - The phase of ongoing replication (P1, P2): HOLD_SECONDS of steady replication under load between the end of the copy and the freeze.
#   - The consistency check after the load: the script tells run-experiment.sh that the migration is done and waits until the load has
#     stopped, so that the check does not fall into the phase of operation on the target.
#   - An abort on request (B2): ABORT_AT=after_hold ends the run before the freeze, the source stays leading.

: "${HOLD_SECONDS:=120}"            # ongoing replication between the end of the copy and the freeze (the flip in 3b)
: "${PROBE_SECONDS:=1}"             # one probe row per this many seconds
: "${SAMPLE_SECONDS:=1}"            # one sample of the slot per this many seconds
: "${LOAD_END_TIMEOUT:=7200}"       # waiting for run-experiment.sh to stop the load, seconds
: "${ABORT_AT:=}"                   # after_hold: abort the run there (B2); empty: no abort

# The table of the probe and the markers on the target. The source has migration.marker with an identity; here the id is a plain key,
# because the rows come from the source, and arrived_at is the time of the target when the row arrives. The consumer of I3 has the same
# table in its schema (lib/i3-target-schema.sql).
# shellcheck disable=SC2034 # used by the scripts that source this file
TARGET_MARKER_SQL="create schema if not exists migration;
  create table if not exists migration.marker (
    id bigint primary key, name text not null, created_at timestamptz not null, arrived_at timestamptz not null default clock_timestamp())"

# source_marker_create OWNER: the schema migration with the table of the markers and the probe on the source, created by the administrators
# as the owner of the tables (so that it can be in the publication). The replication role and the migration role may insert into it.
source_marker_create() {
  src_admin_sql "set role $1;
    create schema migration;
    create table migration.marker (id bigint generated always as identity primary key, name text not null, created_at timestamptz not null default now());
    grant usage on schema migration to \"$SRC_REPL_USER\", \"$SRC_PG_USER\";
    grant select, insert on migration.marker to \"$SRC_REPL_USER\", \"$SRC_PG_USER\"" >/dev/null
}

# --- Background sessions: one psql per task that repeats its statement with \watch (one connection, no token per call) --------------------
# _watch_start HOST USER OUTPUT ERRORS SQL: a psql in the background that runs SQL (ending with \watch) until it is killed; prints its pid.
# It runs in a command substitution: the psql is not a child of the main shell then, _watch_stop only kills it.
_watch_start() {
  local host="$1" user="$2" output="$3" errors="$4" sql="$5" token
  token="$(pg_token)" || die "no token (az login?)"
  printf '%s\n' "$sql" | PGPASSWORD="$token" PGSSLMODE=require psql -X -A -t -q -F ',' -v ON_ERROR_STOP=1 \
    -h "$host" -U "$user" -d "$PG_DATABASE" -f - >>"$output" 2>>"$errors" &
  printf '%s' "$!"
}

_watch_stop() {
  [ -n "$1" ] || return 0
  kill "$1" 2>/dev/null || true
}

PROBE_PID=""
SAMPLER_PID=""

# probe_start OWNER: a probe row in migration.marker of the source every PROBE_SECONDS, as the owner of the tables.
probe_start() {
  [ -z "$PROBE_PID" ] || return 0
  PROBE_PID="$(_watch_start "$SRC_PG_HOST" "$SRC_PG_ADMIN" /dev/null "${RUN_OUT:-${TMPDIR:-/tmp}}/probe.err" \
    "set role $1; insert into migration.marker (name) values ('probe') \\watch i=$PROBE_SECONDS")"
  log "probe of the lag started (one row per $PROBE_SECONDS s in migration.marker of the source)"
}

probe_stop() {
  [ -n "$PROBE_PID" ] || return 0
  _watch_stop "$PROBE_PID"
  PROBE_PID=""
  log "probe of the lag stopped"
}

# wal_sampler_start SLOT: every SAMPLE_SECONDS the state of the slot on the source to wal.csv of the run (B1, B3): the time of the
# server, wal_status, the WAL between the end and the confirmed position (lag_bytes), the WAL held back (zurueckgehalten_bytes). No line
# while the slot does not exist.
wal_sampler_start() {
  [ -n "${RUN_OUT:-}" ] || return 0
  [ -z "$SAMPLER_PID" ] || return 0
  [ -s "$RUN_OUT/wal.csv" ] || echo 'zeit_utc,wal_status,lag_bytes,zurueckgehalten_bytes' >"$RUN_OUT/wal.csv"
  SAMPLER_PID="$(_watch_start "$SRC_PG_HOST" "$SRC_PG_ADMIN" "$RUN_OUT/wal.csv" "$RUN_OUT/wal.err" \
    "select to_char(clock_timestamp() at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"'), coalesce(wal_status, ''),
       coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)::bigint, -1),
       coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)::bigint, -1)
     from pg_replication_slots where slot_name = '$1' \\watch i=$SAMPLE_SECONDS")"
}

wal_sampler_stop() {
  [ -n "$SAMPLER_PID" ] || return 0
  _watch_stop "$SAMPLER_PID"
  SAMPLER_PID=""
}

# marker_arrivals_collect: the rows of migration.marker of the target to verzoegerung.csv of the run (P2, B3): name, the time of the source,
# the arrival on the target, the lag in ms. Call it after the end marker or lag_null (every probe has arrived then) and before the cleanup.
marker_arrivals_collect() {
  [ -n "${RUN_OUT:-}" ] || return 0
  {
    echo 'name,erstellt_utc,angekommen_utc,verzoegerung_ms'
    tgt_admin_sql "select name || ',' || to_char(created_at at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') || ','
        || to_char(arrived_at at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') || ','
        || round(extract(epoch from arrived_at - created_at) * 1000)::bigint
      from migration.marker order by created_at, id"
  } >"$RUN_OUT/verzoegerung.csv" || log "WARNING: the arrivals of the probe could not be read"
  log "arrivals of the probe: $(($(wc -l <"$RUN_OUT/verzoegerung.csv") - 1)) rows in verzoegerung.csv"
}

# measure_stop: everything in the background ends (on every exit of the scripts).
measure_stop() {
  probe_stop
  wal_sampler_stop
}

# hold_ongoing_replication CHECK: HOLD_SECONDS of ongoing replication under load after the end of the copy, its own phase of the evaluation
# (from anfangskopie_ende to the freeze). CHECK is a command run every POLL_SECONDS that fails the run if the replication breaks.
hold_ongoing_replication() {
  local check="$1" t0
  t0="$(now_s)"
  log "ongoing replication for $HOLD_SECONDS s (the phase between the end of the copy and the freeze)"
  while [ $(($(now_s) - t0)) -lt "$HOLD_SECONDS" ]; do
    sleep "${POLL_SECONDS:-10}"
    "$check"
  done
}

# abort_if_requested POINT ITERATION: with ABORT_AT=POINT end the run here, as an abort of the migration before the switch (B2): the event
# abbruch, a mark for run-experiment.sh, then exit 0 (the EXIT trap removes everything of the run, the source stays leading).
abort_if_requested() {
  [ "$ABORT_AT" = "$1" ] || return 0
  event "${run:-}" abbruch "$2: aborted on request at $1 (ABORT_AT), the source stays leading"
  [ -z "${RUN_OUT:-}" ] || : >"$RUN_OUT/abgebrochen"
  migration_done
  exit 0
}

# --- Coordination with run-experiment.sh ---------------------------------------------------------------------------------------------------
# migration_done: tell run-experiment.sh that the migration is over (it starts the load after the switch from here).
migration_done() {
  [ -z "${MIGRATION_DONE_FILE:-}" ] || : >"$MIGRATION_DONE_FILE"
}

# await_end_of_load: migration_done, then wait until run-experiment.sh has stopped the load, so that what comes next (the consistency check)
# is not measured as operation on the target. Without run-experiment.sh (no LOAD_DONE_FILE) it returns at once.
await_end_of_load() {
  local t0
  migration_done
  [ -n "${LOAD_DONE_FILE:-}" ] || return 0
  t0="$(now_s)"
  log "waiting for the end of the load before the checks"
  while [ ! -e "$LOAD_DONE_FILE" ]; do
    [ $(($(now_s) - t0)) -lt "$LOAD_END_TIMEOUT" ] || die "the load did not end in $LOAD_END_TIMEOUT s"
    sleep 2
  done
}

# --- The freeze and the switch, for an exit before the switch (B2: the source stays leading) -------------------------------------------
SOURCE_FROZEN=""
ROUTER_SWITCHED=""

# unfreeze_if_not_switched ITERATION: on an exit after the freeze and before the switch the source takes writes again.
unfreeze_if_not_switched() {
  [ -n "$SOURCE_FROZEN" ] && [ -z "$ROUTER_SWITCHED" ] || return 0
  if write_freeze "$SRC_MAILBOX_URL" false 2>/dev/null; then
    SOURCE_FROZEN=""
    log "$1: the run ended before the switch, the source takes writes again"
  else
    log "WARNING: the source is still frozen (PUT $SRC_MAILBOX_URL/ops/write-freeze)"
  fi
}
