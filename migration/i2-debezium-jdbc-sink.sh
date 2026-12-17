#!/usr/bin/env bash
# Iteration 2: live migration with Debezium, Kafka (Confluent Cloud) and the Debezium JDBC sink.
#
#   publication on the source  ->  Kafka Connect: Debezium source connector (snapshot, then the changes) and the JDBC
#   sink into the target  ->  wait until the snapshot is loaded and the sink has little to read  ->  freeze the writes
#   ->  wait until Debezium has handed everything to Kafka and the sink has read it  ->  copy the sequences  ->  check, export
#   a snapshot of the target  ->  switch the router  ->  validate the foreign keys  ->  remove everything of the run  ->
#   consistency check of the administration service in that snapshot (K1, K2)
#
# Like iteration 1 the source takes writes during the copy, and the freeze starts when the target is almost there. What
# is different (and what the evaluation is about): the sink applies every table on its own, without the order of the
# transactions, so a row can arrive before its parent. Native replication and the lab get around that with
# session_replication_role = replica; the managed server refuses it for the sink (see lab/README.md), so the script
# drops the foreign keys of the target for the copy, adds them back as NOT VALID inside the write freeze (instant) and
# validates them after the switch. The end of the stream is only known through Debezium's commit of its offsets.
#
# Prerequisites (tf-az-proto-source, tf-az-proto-target, tf-confluent, argocd-proto, all applied): the role migration_repl
# with its password in the Key Vault of PROTO SOURCE, Kafka Connect in the TARGET cluster (0 replicas, this script starts
# it), its identity and database role, the Kafka cluster with the accounts and ACLs.
#
# Usage: i2-debezium-jdbc-sink.sh [RUN_ID]   RUN_ID is a load run of the administration service (phases go into its
#                                            events.csv), or empty. RUN_OUT, if set, gets replikation.csv.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
. "$here/lib/common.sh"
# shellcheck source=lib/kafka.sh
. "$here/lib/kafka.sh"
# shellcheck source=lib/checks.sh
. "$here/lib/checks.sh"
# shellcheck source=lib/measure.sh
. "$here/lib/measure.sh"

need az curl jq kubectl psql
pg_token_refresh

: "${LAG_RECORDS:=200}"             # the lag of the sink (records) at which the writes are frozen
: "${LAG_TIMEOUT:=1800}"            # waiting for the snapshot and that lag, seconds
: "${CATCHUP_TIMEOUT:=300}"         # waiting for the end of the stream after the freeze, seconds
: "${POLL_SECONDS:=10}"

run="${1:-}"
stamp="$(date -u +%Y%m%d%H%M%S)"
publication="i2_$stamp"
slot="i2_$stamp"
prefix="i2-$stamp"
source_connector="i2-source-$stamp"
sink_connector="i2-sink-$stamp"
sink_group="connect-$sink_connector"
started=""
owner=""
tgt_owner=""
fk_restore=""      # the statements that add the foreign keys back (NOT VALID), empty if none have been dropped
fk_validate=""     # the statements that validate them

# --- Helpers -----------------------------------------------------------------------------------

# One sample of the slot of Debezium on the source, as "wal_status|lag_bytes|retained_bytes|confirmed_lsn" (empty if none).
slot_sample() {
  src_admin_sql "select coalesce(wal_status,'') || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)::bigint, -1) || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)::bigint, -1) || '|' ||
      coalesce(confirmed_flush_lsn::text, '')
    from pg_replication_slots where slot_name = '$slot'"
}

# record LAG_RECORDS WAL_STATUS LAG_BYTES RETAINED_BYTES: a line of replikation.csv. The columns are those of iteration 1
# (tables_fertig and tables_gesamt are not known here: 0), lag_bytes is only how much the slot is behind: Debezium
# confirms it when Kafka Connect commits its offsets, not when the sink has read.
record() {
  [ -n "${RUN_OUT:-}" ] || return 0
  [ -s "$RUN_OUT/replikation.csv" ] || echo 'zeit_utc,tabellen_fertig,tabellen_gesamt,wal_status,lag_bytes,zurueckgehalten_bytes,sicher_bytes,senke_lag_records' >"$RUN_OUT/replikation.csv"
  printf '%s,0,0,%s,%s,%s,-1,%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$2" "$3" "$4" "$1" >>"$RUN_OUT/replikation.csv"
}

# The foreign keys of the target: how to add them back, and how to validate them, as one statement per line.
fk_statements() { # restore|validate
  if [ "$1" = restore ]; then
    tgt_admin_sql "select format('alter table %s add constraint %I %s not valid;', conrelid::regclass, conname, pg_get_constraintdef(oid))
      from pg_constraint where contype = 'f' and connamespace = 'public'::regnamespace order by conrelid::regclass::text, conname"
  else
    tgt_admin_sql "select format('alter table %s validate constraint %I;', conrelid::regclass, conname)
      from pg_constraint where contype = 'f' and connamespace = 'public'::regnamespace order by conrelid::regclass::text, conname"
  fi
}

# Take everything of the run away again, in whatever state it is. A slot that nobody reads holds the WAL of the source
# back until the disk is full; the topics of a run are not needed afterwards.
cleanup_run() {
  [ -n "$started" ] || return 0
  measure_stop
  log "removing the connectors, the slot, the publication, the schemas migration and the topics of the run"
  connect_api DELETE "/connectors/$sink_connector" >/dev/null 2>&1 || true
  connect_api DELETE "/connectors/$source_connector" >/dev/null 2>&1 || true
  sleep 5
  # The slot is dropped with the connector (slot.drop.on.stop); this is for a connector that could not be stopped.
  src_drop_slot "$slot" 2>/dev/null || true
  if [ -n "$owner" ]; then
    src_admin_sql "set role $owner; drop publication if exists $publication; drop schema if exists migration cascade" >/dev/null 2>&1 \
      || log "WARNING: the publication or the schema migration of the source is still there"
  fi
  tgt_admin_sql "drop schema if exists migration cascade" >/dev/null 2>&1 || log "WARNING: the schema migration of the target is still there"
  # A run that stopped with the foreign keys dropped puts them back (NOT VALID, not validated: the data may be partial).
  if [ -n "$fk_restore" ] && [ -n "$tgt_owner" ]; then
    tgt_admin_sql "set role $tgt_owner; $fk_restore" >/dev/null 2>&1 || log "WARNING: the foreign keys of the target could not be added back (they may be there already)"
    fk_restore=""
  fi
  # In a subshell: a failing call ends it with die, and that must not keep the scale down of Connect from running.
  (kafka_init && delete_topics_with_prefix "$prefix") || log "WARNING: the topics of the run could not be deleted"
  connect_scale 0 || true
  # A worker that has crashed still holds the slot until its pod is gone: try once more.
  src_drop_slot "$slot" 2>/dev/null || true
  log "slots left on the source: $(src_admin_sql "select count(*) from pg_replication_slots")"
}

on_exit() {
  local code=$?
  snapshot_close
  measure_stop
  unfreeze_if_not_switched i2
  if [ -n "$started" ]; then
    [ "$code" -eq 0 ] || event "$run" abbruch "i2: failed, the run is removed" || true
    cleanup_run
  fi
}
# A kill (the runner is stopped, Ctrl-C) must clean up too: the EXIT trap only runs if the shell exits.
trap 'exit 143' TERM INT
trap on_exit EXIT

# --- 1. Preconditions: fail before anything is created ------------------------------------------------
log "checking the preconditions"
kafka_init

[ "$(router_active)" = "source" ] || die "the router does not point to the source"
[ "$(src_admin_sql "show wal_level")" = "logical" ] || die "wal_level of the source is not logical"

src_version="$(src_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
tgt_version="$(tgt_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
[ "$src_version" = "$tgt_version" ] || die "schema versions differ (source $src_version, target $tgt_version)"

tgt_counts="$(tgt_sql "$ROW_COUNTS_SQL")"
if printf '%s' "$tgt_counts" | tr ',' '\n' | grep -v '=0$' >/dev/null; then
  die "the target has rows ($tgt_counts): reset it first (POST /resets with RESET $TGT_ALIAS)"
fi

[ "$(src_admin_sql "select count(*) from pg_replication_slots")" = "0" ] || die "replication slots exist on the source"
[ "$(src_admin_sql "select count(*) from pg_publication")" = "0" ] || die "publications exist on the source"
[ "$(src_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the source (a run that was not cleaned up?)"
[ "$(tgt_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the target (a run that was not cleaned up?)"

kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" get deploy kafka-connect >/dev/null 2>&1 || die "Kafka Connect is not deployed in $CONNECT_NAMESPACE (argocd-proto)"
[ "$(tgt_admin_sql "select count(*) from pg_roles where rolname = '$CONNECT_PG_USER'")" = "1" ] || die "the role $CONNECT_PG_USER does not exist in the target (tf-az-proto-target)"

owner="$(src_admin_sql "select quote_ident(min(tableowner)) from pg_tables where schemaname = 'public'")"
[ "$(src_admin_sql "select count(distinct tableowner) from pg_tables where schemaname = 'public'")" = "1" ] || die "the tables have more than one owner"
tables="$(src_admin_sql "select string_agg(format('%I.%I', schemaname, tablename), ', ' order by tablename)
  from pg_tables where schemaname = 'public' and tablename <> 'flyway_schema_history'")"

tgt_owner="$(tgt_admin_sql "select quote_ident(min(tableowner)) from pg_tables where schemaname = 'public'")"
[ "$(tgt_admin_sql "select count(distinct tableowner) from pg_tables where schemaname = 'public'")" = "1" ] || die "the tables of the target have more than one owner"
# A run that stopped has added the foreign keys back as NOT VALID. The target is empty (checked above), so validating them is instant.
unvalidated="$(tgt_admin_sql "select format('alter table %s validate constraint %I;', conrelid::regclass, conname)
  from pg_constraint where contype = 'f' and connamespace = 'public'::regnamespace and not convalidated")"
if [ -n "$unvalidated" ]; then
  tgt_admin_sql "set role $tgt_owner; $unvalidated" >/dev/null
  log "foreign keys of an earlier run validated on the empty target: $(printf '%s\n' "$unvalidated" | wc -l | tr -d ' ')"
fi

log "schema version $src_version on both sides, target empty, run $stamp"

# --- 2. Publication, Kafka Connect, connectors ---------------------------------------------------------------
started=1
# The table of the probe (lib/measure.sh) on both sides; the sink writes it like the tables of the application.
source_marker_create "$owner"
tgt_admin_sql "$TARGET_MARKER_SQL;
  grant usage on schema migration to \"$CONNECT_PG_USER\";
  grant select, insert, update on migration.marker to \"$CONNECT_PG_USER\"" >/dev/null
src_admin_sql "set role $owner; create publication $publication for table $tables, migration.marker" >/dev/null
log "publication $publication on the source (with migration.marker for the probe)"

# The sink writes every table on its own, so a row can come before its parent: the foreign keys of the target are dropped for the
# copy (the target is empty) and added back inside the write freeze. Cascades are not lost: the source writes the deletes of the
# child rows to the WAL as well, and the sink applies them.
fk_restore="$(fk_statements restore)"
fk_validate="$(fk_statements validate)"
fk_drop="$(tgt_admin_sql "select format('alter table %s drop constraint %I;', conrelid::regclass, conname)
  from pg_constraint where contype = 'f' and connamespace = 'public'::regnamespace order by conrelid::regclass::text, conname")"
[ -n "$fk_drop" ] || die "the target has no foreign keys: is it the schema of the mailbox service?"
tgt_admin_sql "set role $tgt_owner; $fk_drop" >/dev/null
log "foreign keys of the target dropped for the copy: $(printf '%s\n' "$fk_drop" | wc -l | tr -d ' ')"

connect_scale 1
connect_delete_orphans
delete_orphan_topics

event "$run" anfangskopie_start "i2: source connector and JDBC sink created, snapshot"
t_copy="$(now_s)"

source_config="$(jq -nc \
  --arg host "$SRC_PG_HOST" --arg user "$SRC_REPL_USER" --arg db "$PG_DATABASE" \
  --arg pub "$publication" --arg slot "$slot" --arg prefix "$prefix" \
  '{
    "connector.class": "io.debezium.connector.postgresql.PostgresConnector",
    "database.hostname": $host, "database.port": "5432", "database.dbname": $db, "database.user": $user,
    "database.password": "${directory:/secrets/source:source-password}",
    "database.sslmode": "require",
    "plugin.name": "pgoutput",
    "publication.name": $pub, "publication.autocreate.mode": "disabled",
    "slot.name": $slot, "slot.drop.on.stop": "true",
    "topic.prefix": $prefix,
    "schema.include.list": "public,migration", "table.exclude.list": "public.flyway_schema_history",
    "snapshot.mode": "initial",
    "snapshot.fetch.size": "200", "max.batch.size": "512", "max.queue.size": "2048", "max.queue.size.in.bytes": "134217728",
    "tombstones.on.delete": "false",
    "heartbeat.interval.ms": "10000",
    "topic.creation.default.replication.factor": "3", "topic.creation.default.partitions": "3",
    "key.converter": "org.apache.kafka.connect.json.JsonConverter", "key.converter.schemas.enable": "true",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter", "value.converter.schemas.enable": "true",
    "tasks.max": "1"
  }')"
connect_api PUT "/connectors/$source_connector/config" "$source_config" >/dev/null
connector_wait_running "$source_connector"
log "source connector $source_connector runs"

# The sink subscribes by pattern (topics.regex), and Kafka finds topics that are created later only when its metadata is refreshed, every 5
# minutes by default. Debezium creates the topic of a table when it reads it, so the sink would wait for the next tables for minutes.
sink_url="jdbc:postgresql://$TGT_PG_HOST:5432/$PG_DATABASE?sslmode=require&authenticationPluginClassName=com.azure.identity.extensions.jdbc.postgresql.AzurePostgresqlAuthenticationPlugin"
sink_config="$(jq -nc \
  --arg url "$sink_url" --arg user "$CONNECT_PG_USER" --arg regex "$prefix\\.(public|migration)\\..*" \
  '{
    "connector.class": "io.debezium.connector.jdbc.JdbcSinkConnector",
    "connection.url": $url, "connection.username": $user,
    "topics.regex": $regex,
    "collection.name.format": "${source.schema}.${source.table}",
    "insert.mode": "upsert", "primary.key.mode": "record_key",
    "delete.enabled": "true", "schema.evolution": "none",
    "batch.size": "200", "consumer.override.max.poll.records": "200",
    "consumer.override.metadata.max.age.ms": "10000",
    "tasks.max": "1"
  }')"
connect_api PUT "/connectors/$sink_connector/config" "$sink_config" >/dev/null
connector_wait_running "$sink_connector"
log "sink connector $sink_connector runs"
probe_start "$owner"
wal_sampler_start "$slot"

# --- 3. Wait for the snapshot and for a small lag ----------------------------------------------------------
log "waiting for the snapshot (the source keeps taking writes)"
start="$(now_s)"
snapshot_done=""
small=0
while :; do
  sleep "$POLL_SECONDS"
  # grep -c, not grep -q: with pipefail, a grep that stops at the first match kills kubectl with SIGPIPE while the log is still being written,
  # the pipeline fails, and the end of the snapshot is never seen (a log of a 10 GB snapshot is large enough for that; a 1 GB one was not).
  if [ -z "$snapshot_done" ] && [ "$(kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" logs deploy/kafka-connect -c connect --tail=-1 2>/dev/null | grep -c "Snapshot completed")" != "0" ]; then
    snapshot_done=1
    log "Debezium has read the snapshot"
  fi
  IFS='|' read -r wal_status lag retained _ <<<"$(slot_sample)"
  sink_lag="$(group_lag "$sink_group" "$prefix.public.")"
  record "$sink_lag" "${wal_status:-}" "${lag:--1}" "${retained:--1}"
  log "snapshot ${snapshot_done:-running}, sink lag $sink_lag records, slot ${wal_status:-none}, held back ${retained:--1} B"
  connector_check "$source_connector"
  connector_check "$sink_connector"
  if [ -n "$snapshot_done" ] && [ "$sink_lag" -ge 0 ] && [ "$sink_lag" -le "$LAG_RECORDS" ]; then
    small=$((small + 1))
  else
    small=0
  fi
  [ "$small" -ge 2 ] && break
  [ $(($(now_s) - start)) -lt "$LAG_TIMEOUT" ] || die "the snapshot and the sink did not catch up in $LAG_TIMEOUT s"
done
event "$run" anfangskopie_ende "snapshot and sink: $(($(now_s) - t_copy)) s"

# --- 3b. Ongoing replication, then an abort if it is asked for (B2) -------------------------------------------
i2_poll() {
  IFS='|' read -r wal_status lag retained _ <<<"$(slot_sample)"
  record "$(group_lag "$sink_group" "$prefix.public.")" "${wal_status:-}" "${lag:--1}" "${retained:--1}"
  connector_check "$source_connector"
  connector_check "$sink_connector"
}
hold_ongoing_replication i2_poll
abort_if_requested after_hold i2

# --- 4. Freeze and drain -----------------------------------------------------------------------------------
# The session that exports the snapshot of the target for the checks: opened now, so that only the export is part of the downtime.
# The token for every call until the switch is taken now as well, so that no call inside the freeze asks az.
pg_token_refresh
snapshot_session_open
probe_stop
t_freeze="$(now_s)"
SOURCE_FROZEN=1
write_freeze "$SRC_MAILBOX_URL" true 10
event "$run" schreibstopp "i2: writes refused until the router points to the target"

sleep 2
# Debezium flushes the position of the slot only when a table that it captures produces an event (or a heartbeat that writes to one): with
# the source frozen nothing does, and the slot stays behind the end of the WAL for ever. One update that changes nothing, in a captured
# table, gives it that event. The position to wait for is one inside that transaction (read before its commit): the first commit that
# Debezium confirms after it ends later, so the slot is at or beyond that position exactly when the transaction has been processed.
# (The position of the WAL after the commit does not work: a record that the server writes on its own in between, like the running
# transactions that the background writer logs, is beyond everything Debezium will ever confirm.) This is a write of the procedure
# itself after the freeze and a property of Debezium without a marker table (iteration 3 has one).
final_lsn="$(printf '%s\n' "set role $owner;" "begin;" \
  "update public.mailbox set used_bytes = used_bytes where user_id = (select min(user_id) from public.mailbox);" \
  "select pg_current_wal_lsn();" "commit;" | psql_stdin "$SRC_PG_HOST" "$SRC_PG_ADMIN" | grep -E '^[0-9A-F]+/[0-9A-F]+$' | tail -1)"
[ -n "$final_lsn" ] || die "could not read the position of the update after the freeze (not switched, the freeze of the source is lifted on exit)"
log "final position of the source: $final_lsn (inside one update that changes nothing)"
start="$(now_s)"

# 1. Debezium has handed everything up to the final position to Kafka. It confirms the slot when Kafka Connect has
#    committed its offsets (offset.flush.interval.ms, 10 s), so this is the part of the downtime that this iteration
#    cannot make shorter without a marker.
while :; do
  [ "$(src_admin_sql "select coalesce(confirmed_flush_lsn >= '$final_lsn'::pg_lsn, false) from pg_replication_slots where slot_name = '$slot'")" = "t" ] && break
  [ $(($(now_s) - start)) -lt "$CATCHUP_TIMEOUT" ] || die "Debezium did not confirm $final_lsn in $CATCHUP_TIMEOUT s (not switched, the freeze of the source is lifted on exit)"
  sleep 1
done
log "Debezium has confirmed $final_lsn after $(($(now_s) - t_freeze)) s"

# 2. The sink has read everything that is in Kafka (twice in a row, so that a record on its way is not missed).
zero=0
while [ "$zero" -lt 2 ]; do
  [ "$(group_lag "$sink_group" "$prefix.public.")" = "0" ] && zero=$((zero + 1)) || zero=0
  [ $(($(now_s) - start)) -lt "$CATCHUP_TIMEOUT" ] || die "the sink did not read everything in $CATCHUP_TIMEOUT s (not switched, the freeze of the source is lifted on exit)"
  sleep 1
done
event "$run" lag_null "i2: Debezium and the sink have everything up to $final_lsn, $(($(now_s) - t_freeze)) s after the freeze"

# --- 5. Sequences, check, switch ---------------------------------------------------------------------------
# The sink does not move the values of the sequences: copy them now that nothing is written.
log "copying the values of the sequences"
setvals="$(src_sql "select format('select setval(%L, %s, true);', quote_ident(schemaname) || '.' || quote_ident(sequencename), last_value)
  from pg_sequences where schemaname = 'public' and last_value is not null")"
[ -z "$setvals" ] || tgt_admin_sql "$setvals" >/dev/null

# The foreign keys come back as NOT VALID (checked for new rows, not for the old ones): instant, and the target takes writes with
# them. They are validated after the switch.
t_fk="$(now_s)"
tgt_admin_sql "set role $tgt_owner; $fk_restore" >/dev/null
fk_restore=""
log "foreign keys added back (NOT VALID) in $(($(now_s) - t_fk)) s"

# Inside the write freeze, so its time is downtime: both sides are counted at once.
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

# The state at the end of the migration, for the consistency check: after the switch the application writes to the target. The foreign
# keys are back (NOT VALID), so the check counts the rows without their parent in this state (K4).
snapshot_export || die "the snapshot of the target could not be exported (not switched, the freeze of the source is lifted on exit)"
log "snapshot $snapshot_id of the target exported"

event "$run" umschalten_start "router to the target"
router_switch target
ROUTER_SWITCHED=1
event "$run" umschalten_ende "answers carry X-Database: target"
marker_arrivals_collect
log "downtime of the writes: $(($(now_s) - t_freeze)) s (from the write freeze to the router switch)"

# --- 6. Validate the foreign keys (the target is live now) and remove the run ----------------------------------
# VALIDATE CONSTRAINT scans the child table and only blocks other changes of the schema, not the writes. How long it takes
# is part of the result: until then the foreign keys of the old rows are not proven.
t_validate="$(now_s)"
tgt_admin_sql "set role $tgt_owner; $fk_validate" >/dev/null
note fk_validierung_s "$(($(now_s) - t_validate))"

# Remove the run (the trap does it too, if something above fails) -----------------------------------
cleanup_run
started=""

# --- 7. K1 and K2: the consistency check in the exported snapshot (the source needs none: it is frozen) -----------
consistency_check false
snapshot_close
