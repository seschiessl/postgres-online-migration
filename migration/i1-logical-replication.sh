#!/usr/bin/env bash
# Iteration 1: live migration with the native logical replication of PostgreSQL.
#
#   publication on the source  ->  subscription on the target (copies the data, then follows the changes)
#   ->  wait until every table is copied and the lag is small  ->  freeze the writes  ->  wait until the
#   target has everything  ->  copy the sequences  ->  check, export a snapshot of the target  ->  switch the router  ->
#   remove the replication  ->  consistency check of the administration service in that snapshot (K1, K2)
#
# The source takes writes during the whole copy: the freeze starts only when the target is almost there, so the
# downtime is the catch-up of the last changes, not the copy of the data (that is the difference to iteration 0).
#
# Who does what:
#   - the publication is created on the source by the administrators group, as the owner of the tables (SET ROLE),
#   - the subscription is created on the target by the administrators group (member of pg_create_subscription),
#   - the target connects to the source as the native role migration_repl (REPLICATION, read only), because a
#     replication connection cannot sign in with an Entra token. Its password is read from the Key Vault.
#
# Usage: i1-logical-replication.sh [RUN_ID]   RUN_ID is a load run of the administration service (phases go into
#                                             its events.csv), or empty.
# The lag during the run is written to $RUN_OUT/replikation.csv if RUN_OUT is set (run-experiment.sh does); the lag in time from the
# probe to verzoegerung.csv, the WAL held back every second to wal.csv (lib/measure.sh).
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
. "$here/lib/common.sh"
# shellcheck source=lib/checks.sh
. "$here/lib/checks.sh"
# shellcheck source=lib/measure.sh
. "$here/lib/measure.sh"

need az curl jq kubectl psql
pg_token_refresh

: "${PUBLICATION:=i1_pub}"
: "${SUBSCRIPTION:=i1_sub}"
: "${SYNC_TIMEOUT:=10800}"          # the copy of all tables, seconds
: "${LAG_THRESHOLD_BYTES:=262144}"  # the lag at which the writes are frozen
: "${LAG_TIMEOUT:=900}"             # waiting for that lag, seconds
: "${CATCHUP_TIMEOUT:=180}"         # waiting for the last changes after the freeze, seconds
: "${POLL_SECONDS:=10}"
: "${ERROR_POLLS_LIMIT:=3}"          # abort when the subscription reports new errors in this many polls in a row

run="${1:-}"
replication_started=""

# --- Helpers -----------------------------------------------------------------------------------

# The connection string of the subscription: the target signs in to the source as the replication role.
conninfo_sql() {
  local conn
  conn="host=$SRC_PG_HOST port=5432 dbname=$PG_DATABASE user=$SRC_REPL_USER sslmode=require password=$(repl_password)"
  # In an SQL string literal a quote is doubled (the generated password has none, a name might).
  printf '%s' "$conn" | sed "s/'/''/g"
}

# One sample of the slot on the source, as "wal_status|lag_bytes|retained_bytes|safe_wal_size" (empty if no slot).
slot_sample() {
  src_admin_sql "select coalesce(wal_status,'') || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)::bigint, -1) || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)::bigint, -1) || '|' ||
      coalesce(safe_wal_size, -1)
    from pg_replication_slots where slot_name = '$SUBSCRIPTION'"
}

# tables_ready|tables_total on the target.
sync_state() {
  tgt_admin_sql "select count(*) filter (where srsubstate = 'r') || '|' || count(*)
    from pg_subscription_rel r join pg_subscription s on s.oid = r.srsubid where s.subname = '$SUBSCRIPTION'"
}

# How many tables have left the state "i" (init): the copy of a table starts with a worker of its own.
tables_started() {
  tgt_admin_sql "select count(*) from pg_subscription_rel r join pg_subscription s on s.oid = r.srsubid
    where s.subname = '$SUBSCRIPTION' and r.srsubstate <> 'i'"
}

errors_of_subscription() {
  tgt_admin_sql "select coalesce(sum(apply_error_count + sync_error_count), 0)
    from pg_stat_subscription_stats where subname = '$SUBSCRIPTION'"
}

# The counters of the subscription count every error of its workers, also a lost connection, after which the worker
# starts again by itself and carries on. One new error is therefore a note of the run (replikationsfehler in zusatz.csv, it is
# counted in summary.csv), not the end of it; the run stops when new errors come in ERROR_POLLS_LIMIT polls in a row,
# which is a worker that does not recover (a conflict, a missing privilege).
errors_seen=0
error_streak=0
check_subscription_errors() {
  local now
  now="$(errors_of_subscription)"
  if [ "${now:-0}" -gt "$errors_seen" ]; then
    error_streak=$((error_streak + 1))
    note replikationsfehler "i1: $((now - errors_seen)) new error(s) of the subscription, $now in total (see the log of the target server)"
    errors_seen="$now"
    [ "$error_streak" -lt "$ERROR_POLLS_LIMIT" ] \
      || die "the subscription reports errors in $ERROR_POLLS_LIMIT polls in a row (see the log of the target server)"
  else
    error_streak=0
  fi
}

# record READY TOTAL STATUS LAG RETAINED SAFE: one line of replikation.csv (the WAL that the slot holds back
# is requirement B1 of the thesis).
record() {
  [ -n "${RUN_OUT:-}" ] || return 0
  [ -s "$RUN_OUT/replikation.csv" ] || echo 'zeit_utc,tabellen_fertig,tabellen_gesamt,wal_status,lag_bytes,zurueckgehalten_bytes,sicher_bytes' >"$RUN_OUT/replikation.csv"
  printf '%s,%s,%s,%s,%s,%s,%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$@" >>"$RUN_OUT/replikation.csv"
}

# Take the replication away again, whatever state it is in. It must not stay: a slot that nobody reads holds the
# WAL of the source back until the disk is full.
drop_replication() {
  [ -n "$replication_started" ] || return 0
  wal_sampler_stop
  log "removing the subscription, the slot, the publication and the schemas migration"
  if ! tgt_admin_sql "drop subscription if exists $SUBSCRIPTION" >/dev/null 2>&1; then
    log "DROP SUBSCRIPTION did not work, detaching the slot and trying again"
    tgt_admin_sql "alter subscription $SUBSCRIPTION disable" >/dev/null 2>&1 || true
    tgt_admin_sql "alter subscription $SUBSCRIPTION set (slot_name = none)" >/dev/null 2>&1 || true
    tgt_admin_sql "drop subscription if exists $SUBSCRIPTION" >/dev/null 2>&1 || log "WARNING: the subscription is still there"
  fi
  # As the administrators: the migration group no longer has REPLICATION (replication connections use migration_repl).
  src_drop_slot "$SUBSCRIPTION" 2>/dev/null || true
  if [ -n "${owner:-}" ]; then
    src_admin_sql "set role $owner; drop publication if exists $PUBLICATION; drop schema if exists migration cascade" >/dev/null 2>&1 \
      || log "WARNING: the publication or the schema migration of the source is still there"
  fi
  tgt_admin_sql "drop schema if exists migration cascade" >/dev/null 2>&1 || log "WARNING: the schema migration of the target is still there"
  log "slots left on the source: $(src_admin_sql "select count(*) from pg_replication_slots")"
}

on_exit() {
  local code=$?
  snapshot_close
  measure_stop
  unfreeze_if_not_switched i1
  if [ -n "$replication_started" ]; then
    [ "$code" -eq 0 ] || event "$run" abbruch "i1: failed, the replication is removed" || true
    drop_replication
  fi
}
# A kill (the runner is stopped, Ctrl-C) must remove the replication too: the EXIT trap only runs if the shell exits.
trap 'exit 143' TERM INT
trap on_exit EXIT

# --- 1. Preconditions: fail before anything is created ------------------------------------------------
log "checking the preconditions"

[ "$(router_active)" = "source" ] || die "the router does not point to the source"

[ "$(src_admin_sql "show wal_level")" = "logical" ] || die "wal_level of the source is not logical"

src_version="$(src_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
tgt_version="$(tgt_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
[ "$src_version" = "$tgt_version" ] || die "schema versions differ (source $src_version, target $tgt_version)"

tgt_counts="$(tgt_sql "$ROW_COUNTS_SQL")"
if printf '%s' "$tgt_counts" | tr ',' '\n' | grep -v '=0$' >/dev/null; then
  die "the target has rows ($tgt_counts): reset it first (POST /resets with RESET $TGT_ALIAS)"
fi

[ "$(src_admin_sql "select count(*) from pg_publication where pubname = '$PUBLICATION'")" = "0" ] || die "publication $PUBLICATION exists on the source"
[ "$(src_admin_sql "select count(*) from pg_replication_slots")" = "0" ] || die "replication slots exist on the source"
[ "$(tgt_admin_sql "select count(*) from pg_subscription")" = "0" ] || die "a subscription exists on the target"
[ "$(src_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the source (a run that was not cleaned up?)"
[ "$(tgt_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the target (a run that was not cleaned up?)"

owner="$(src_admin_sql "select quote_ident(min(tableowner)) from pg_tables where schemaname = 'public'")"
[ "$(src_admin_sql "select count(distinct tableowner) from pg_tables where schemaname = 'public'")" = "1" ] || die "the tables have more than one owner"
tables="$(src_admin_sql "select string_agg(format('%I.%I', schemaname, tablename), ', ' order by tablename)
  from pg_tables where schemaname = 'public' and tablename <> 'flyway_schema_history'")"

log "schema version $src_version on both sides, target empty, no replication objects, owner of the tables $owner"

# --- 2. Publication, subscription: from here on a replication exists that has to be removed again ------------
replication_started=1
# The table of the probe (lib/measure.sh) on both sides; the subscription carries it like the tables of the application.
source_marker_create "$owner"
tgt_admin_sql "$TARGET_MARKER_SQL" >/dev/null
src_admin_sql "set role $owner; create publication $PUBLICATION for table $tables, migration.marker" >/dev/null
log "publication $PUBLICATION on the source (with migration.marker for the probe)"

event "$run" anfangskopie_start "create subscription, copy_data"
t_copy="$(now_s)"
printf "CREATE SUBSCRIPTION %s CONNECTION '%s' PUBLICATION %s WITH (copy_data = true);\n" \
  "$SUBSCRIPTION" "$(conninfo_sql)" "$PUBLICATION" | psql_stdin "$TGT_PG_HOST" "$TGT_PG_ADMIN"
log "subscription $SUBSCRIPTION on the target"
probe_start "$owner"
wal_sampler_start "$SUBSCRIPTION"

# --- 3. Wait for the copy of all tables ----------------------------------------------------------------------
log "waiting for the copy of the tables (the source keeps taking writes)"
start="$(now_s)"
while :; do
  sleep "$POLL_SECONDS"
  IFS='|' read -r ready total <<<"$(sync_state)"
  IFS='|' read -r wal_status lag retained safe <<<"$(slot_sample)"
  record "$ready" "$total" "${wal_status:-}" "${lag:--1}" "${retained:--1}" "${safe:--1}"
  log "tables ready $ready/$total, slot ${wal_status:-none}, lag ${lag:--1} B, held back ${retained:--1} B"
  check_subscription_errors
  [ "${total:-0}" != "0" ] && [ "$ready" = "$total" ] && break
  elapsed=$(($(now_s) - start))
  [ "$elapsed" -lt "$SYNC_TIMEOUT" ] || die "the copy did not finish in $SYNC_TIMEOUT s"
  [ "$elapsed" -lt 180 ] || [ "$(tables_started)" != "0" ] \
    || die "no table has started to copy after 180 s: the copy workers get no slot (raise max_worker_processes of the target, see the README of tf-az-proto-target)"
  [ "$elapsed" -lt 120 ] || [ -n "${wal_status:-}" ] || die "no slot on the source after 120 s: the target does not reach the source"
done
event "$run" anfangskopie_ende "copy took $(($(now_s) - t_copy)) s"

# --- 3b. Ongoing replication, then an abort if it is asked for (B2) ---------------------------------------------
i1_poll() {
  IFS='|' read -r wal_status lag retained safe <<<"$(slot_sample)"
  record "$ready" "$total" "${wal_status:-}" "${lag:--1}" "${retained:--1}" "${safe:--1}"
  check_subscription_errors
}
hold_ongoing_replication i1_poll
abort_if_requested after_hold i1

# --- 4. Wait until the lag is small, then freeze ---------------------------------------------------------------
log "waiting for a lag below $LAG_THRESHOLD_BYTES B"
start="$(now_s)"
while :; do
  IFS='|' read -r wal_status lag retained safe <<<"$(slot_sample)"
  record "$ready" "$total" "$wal_status" "$lag" "$retained" "$safe"
  log "lag $lag B"
  check_subscription_errors
  [ "$lag" -ge 0 ] && [ "$lag" -le "$LAG_THRESHOLD_BYTES" ] && break
  [ $(($(now_s) - start)) -lt "$LAG_TIMEOUT" ] || die "the lag did not fall below $LAG_THRESHOLD_BYTES B in $LAG_TIMEOUT s"
  sleep 2
done

# The session that exports the snapshot of the target for the checks: opened now, so that only the export is part of the downtime.
# The token for every call until the switch is taken now as well, so that no call inside the freeze asks az.
pg_token_refresh
snapshot_session_open
probe_stop
t_freeze="$(now_s)"
SOURCE_FROZEN=1
write_freeze "$SRC_MAILBOX_URL" true 10
event "$run" schreibstopp "i1: writes refused until the router points to the target"

# The requests under way finish, then the position of the source is the final one.
sleep 2
final_lsn="$(src_admin_sql "select pg_current_wal_lsn()")"
log "final position of the source: $final_lsn"
start="$(now_s)"
while :; do
  [ "$(src_admin_sql "select coalesce(confirmed_flush_lsn >= '$final_lsn'::pg_lsn, false) from pg_replication_slots where slot_name = '$SUBSCRIPTION'")" = "t" ] && break
  [ $(($(now_s) - start)) -lt "$CATCHUP_TIMEOUT" ] || die "the target did not reach $final_lsn in $CATCHUP_TIMEOUT s (not switched, the freeze of the source is lifted on exit)"
  sleep 1
done
event "$run" lag_null "i1: the target has everything up to $final_lsn, $(($(now_s) - t_freeze)) s after the freeze"
IFS='|' read -r wal_status lag retained safe <<<"$(slot_sample)"
record "$ready" "$total" "$wal_status" "$lag" "$retained" "$safe"

# --- 5. Sequences, check, switch ---------------------------------------------------------------------------------
# Logical replication does not carry the values of the sequences: copy them now that nothing is written.
log "copying the values of the sequences"
setvals="$(src_sql "select format('select setval(%L, %s, true);', quote_ident(schemaname) || '.' || quote_ident(sequencename), last_value)
  from pg_sequences where schemaname = 'public' and last_value is not null")"
[ -z "$setvals" ] || tgt_admin_sql "$setvals" >/dev/null

# This check is inside the write freeze, so its time is part of the downtime: both sides are counted at once.
log "counting the rows on both sides"
t_count="$(now_s)"
counts_file="$(mktemp)"
src_sql "$ROW_COUNTS_SQL" >"$counts_file" &
counting=$!
tgt_counts="$(tgt_sql "$ROW_COUNTS_SQL")"
wait "$counting" || die "counting the rows of the source failed"
src_counts="$(cat "$counts_file")"
rm -f "$counts_file"
log "counting took $(($(now_s) - t_count)) s"
[ "$src_counts" = "$tgt_counts" ] || {
  log "source: $src_counts"
  log "target: $tgt_counts"
  die "the row counts differ, not switching (not switched, the freeze of the source is lifted on exit)"
}
log "row counts equal: $src_counts"

# The state at the end of the migration, for the consistency check: after the switch the application writes to the target.
snapshot_export || die "the snapshot of the target could not be exported (not switched, the freeze of the source is lifted on exit)"
log "snapshot $snapshot_id of the target exported"

event "$run" umschalten_start "router to the target"
router_switch target
ROUTER_SWITCHED=1
event "$run" umschalten_ende "answers carry X-Database: target"
log "downtime of the writes: $(($(now_s) - t_freeze)) s (from the write freeze to the router switch)"
marker_arrivals_collect

# --- 6. Remove the replication (the trap does it too, if something above fails) ---------------------------------
drop_replication
replication_started=""

# --- 7. K1 and K2: the consistency check in the exported snapshot (the source needs none: it is frozen) -----------
consistency_check false
snapshot_close
