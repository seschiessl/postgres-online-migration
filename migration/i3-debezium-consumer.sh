#!/usr/bin/env bash
# Iteration 3: live migration with Debezium, Kafka (Confluent Cloud) and the own consumer. Started through i3a-debezium-consumer.sh
# (VARIANT=i3a: a write freeze for the cutover) or i3b-debezium-consumer.sh (VARIANT=i3b: the cutover without a write freeze).
#
#   marker table and publication on the source  ->  Kafka Connect: Debezium source connector (snapshot, then the changes)  ->
#   the consumer loads the snapshot in the order of the foreign keys and then applies whole transactions of the source in
#   the order of their commits  ->  start marker: from there on strict  ->  small lag  ->  freeze the writes  ->  wait for
#   the writes in flight, end marker  ->  the consumer has applied it  ->  copy the sequences  ->  check, export a snapshot of
#   the target  ->  switch the router  ->  consistency check in that snapshot  ->  remove everything of the run
#
# 3b: the same up to the small lag, then (no freeze) the sequences of the target ahead of the source, triggers on the target that
#   record the rows the application writes there, the consumer told "the target leads"  ->  small lag  ->  switch the router  ->
#   freeze the source (what still reaches it gets a 503)  ->  wait for the writes in flight, end marker  ->  the consumer has
#   applied it  ->  end of the cutover (C1): export a snapshot of the target, drop the triggers  ->  checks in that snapshot (what the
#   design counts: skipped events, lost updates of the counters; the consistency check of the administration service)  ->  close the
#   snapshot  ->  remove everything of the run
#
# What is different from iteration 2 (docs/i3-design.md): the target is a committed state of the source while the stream
# runs, the end of the stream is known from a marker (not from Debezium's commit of its offsets), and nothing needs
# session_replication_role.
#
# Prerequisites (tf-az-proto-source, tf-az-proto-target, tf-confluent, argocd-proto, service-migration-consumer, all applied
# and deployed): the role migration_repl, Kafka Connect and the consumer in the TARGET cluster (0 replicas, this script starts
# them), the identity and database role of the consumer, the Kafka cluster with the accounts and ACLs, the administration service
# with targetSnapshot and the event trigger_entfernt (lib-api-contracts v0.3.0).
#
# Usage: i3a-debezium-consumer.sh|i3b-debezium-consumer.sh [RUN_ID]   RUN_ID is a load run of the administration service (phases go into its
#                                            events.csv), or empty. RUN_OUT, if set, gets replikation.csv.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/common.sh
. "$here/lib/common.sh"
# shellcheck source=lib/kafka.sh
. "$here/lib/kafka.sh"
# shellcheck source=lib/consumer.sh
. "$here/lib/consumer.sh"
# shellcheck source=lib/checks.sh
. "$here/lib/checks.sh"
# shellcheck source=lib/measure.sh
. "$here/lib/measure.sh"

variant="${VARIANT:-i3a}"
case "$variant" in i3a | i3b) ;; *) die "VARIANT is i3a or i3b" ;; esac

need az curl jq kubectl psql
pg_token_refresh

: "${LAG_MS:=2000}"                 # the lag of the consumer (ms) at which the writes are frozen
: "${LAG_TIMEOUT:=3600}"            # waiting for the snapshot, the start marker and that lag, seconds
: "${CATCHUP_TIMEOUT:=300}"         # waiting for the end marker after the freeze, seconds
: "${POLL_SECONDS:=10}"
# The sequences of the target are set this far ahead of the source before the flip (3b), so that a row that the application creates on the
# target cannot get the id of a row that was created on the source a moment before and has not arrived yet.
: "${SEQ_MARGIN:=1000000}"
: "${FLIP_LAG_MS:=500}"             # 3b: the lag of the consumer (ms) at which the router is switched
: "${FLIP_TIMEOUT:=300}"            # 3b: waiting for the consumer to lead and for that lag, seconds
: "${TRIGGER_LOCK_TIMEOUT:=2s}"     # 3b: lock_timeout of each DROP TRIGGER at the end of the cutover
: "${TRIGGER_DROP_TRIES:=5}"        # 3b: attempts to drop the triggers; if they stay, the run fails (R2)
# 1: drop the foreign keys that a table has to itself (folder.parent_id, message.in_reply_to) for the snapshot and validate them as soon as it is
# loaded. Only for a consumer before the fix of 25.11.2026 (service-migration-consumer #3): its way for these rows (an insert that fails, a
# savepoint per row, tried again) was far too slow for 355,000 messages whose replies come before their originals in another partition (a log
# of 500 MB in a quarter of an hour, then "out of shared memory"). The consumer orders these rows itself now, so this is 0 by default.
: "${DROP_SELF_FKS:=0}"

run="${1:-}"
stamp="$(date -u +%Y%m%d%H%M%S)"
publication="i3_$stamp"
slot="i3_$stamp"
prefix="i3-$stamp"
source_connector="i3-source-$stamp"
consumer_run="$variant-$stamp"
started=""
owner=""
owner_name=""
tgt_owner=""
selffk_restore=""   # the statements that add the dropped foreign keys back (NOT VALID), empty if none are dropped
selffk_validate=""

# --- Helpers -----------------------------------------------------------------------------------

# One sample of the slot of Debezium on the source, as "wal_status|lag_bytes|retained_bytes" (empty if none). In iteration 3
# lag_bytes is NOT the replication lag: the slot is confirmed when Kafka Connect commits its offsets, so it shows how much WAL
# the source keeps (B1). The replication lag is consumer_lag_ms and marker_lag_ms of the status of the consumer.
slot_sample() {
  src_admin_sql "select coalesce(wal_status,'') || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)::bigint, -1) || '|' ||
      coalesce(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)::bigint, -1)
    from pg_replication_slots where slot_name = '$slot'"
}

# record WAL_STATUS LAG_BYTES RETAINED_BYTES: a line of replikation.csv, with the columns of iteration 1 and of the consumer.
record() {
  [ -n "${RUN_OUT:-}" ] || return 0
  [ -s "$RUN_OUT/replikation.csv" ] || echo 'zeit_utc,tabellen_fertig,tabellen_gesamt,wal_status,lag_bytes,zurueckgehalten_bytes,sicher_bytes,consumer_lag_tx,consumer_lag_ms,marker_lag_ms,uebersprungen_vor_start,konflikte_uebersprungen,konflikte_verletzt' >"$RUN_OUT/replikation.csv"
  local c
  c="$(consumer_field '[.consumer_lag_tx, .consumer_lag_ms, .marker_lag_ms, .skipped_before_start, .skipped_conflicts, .skipped_violations] | map(tostring) | join(",")')"
  printf '%s,0,0,%s,%s,%s,-1,%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" "$3" "${c:--1,-1,-1,-1,-1,-1}" >>"$RUN_OUT/replikation.csv"
}

# Take everything of the run away again, in whatever state it is. A slot that nobody reads holds the WAL of the source
# back until the disk is full; the topics of a run are not needed afterwards.
cleanup_run() {
  [ -n "$started" ] || return 0
  # An abort between the export and the end of the checks leaves the exporting transaction open.
  snapshot_close
  measure_stop
  log "removing the consumer, the connector, the slot, the publication, the helper schemas and the topics of the run"
  consumer_stop || true
  connect_api DELETE "/connectors/$source_connector" >/dev/null 2>&1 || true
  sleep 5
  # The slot is dropped with the connector (slot.drop.on.stop); this is for a connector that could not be stopped.
  src_drop_slot "$slot" 2>/dev/null || true
  if [ -n "$owner" ]; then
    src_admin_sql "set role $owner; drop publication if exists $publication; drop schema if exists migration cascade" >/dev/null 2>&1 || log "WARNING: the publication or the schema migration of the source is still there"
  fi
  tgt_admin_sql "drop schema if exists migration cascade" >/dev/null 2>&1 || log "WARNING: the schema migration of the target is still there"
  # The triggers of 3b depend on a function of that schema and go with it.
  [ "$(tgt_admin_sql "select count(*) from pg_trigger where tgname = 'i3b_target_writes'" 2>/dev/null)" = "0" ] || log "WARNING: triggers of iteration 3b are still on the target"
  if [ -n "$selffk_restore" ] && [ -n "$tgt_owner" ]; then
    tgt_admin_sql "set role $tgt_owner; $selffk_restore" >/dev/null 2>&1 || log "WARNING: the self-referencing foreign keys of the target could not be added back"
    selffk_restore=""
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
  unfreeze_if_not_switched "$variant"
  if [ -n "$started" ]; then
    [ "$code" -eq 0 ] || event "$run" abbruch "$variant: failed, the run is removed" || true
    cleanup_run
  fi
}
# A kill (the runner is stopped, Ctrl-C) must clean up too: the EXIT trap only runs if the shell exits.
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

[ "$(src_admin_sql "select count(*) from pg_replication_slots")" = "0" ] || die "replication slots exist on the source"
[ "$(src_admin_sql "select count(*) from pg_publication")" = "0" ] || die "publications exist on the source"
[ "$(src_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the source (a run that was not cleaned up?)"
[ "$(tgt_admin_sql "select count(*) from pg_namespace where nspname = 'migration'")" = "0" ] || die "the schema migration exists on the target (a run that was not cleaned up?)"

kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" get deploy kafka-connect >/dev/null 2>&1 || die "Kafka Connect is not deployed in $CONNECT_NAMESPACE (argocd-proto)"
kubectl --context "$TGT_CONTEXT" -n "$CONSUMER_NAMESPACE" get deploy migration-consumer >/dev/null 2>&1 || die "the consumer is not deployed in $CONSUMER_NAMESPACE (argocd-proto)"
[ "$(tgt_admin_sql "select count(*) from pg_roles where rolname = '$CONSUMER_PG_USER'")" = "1" ] || die "the role $CONSUMER_PG_USER does not exist in the target (tf-az-proto-target)"
[ "$variant" = "i3a" ] || consistency_check_preconditions
kafka_init

owner="$(src_admin_sql "select quote_ident(min(tableowner)) from pg_tables where schemaname = 'public'")"
owner_name="$(src_admin_sql "select min(tableowner) from pg_tables where schemaname = 'public'")"
tgt_owner="$(tgt_admin_sql "select quote_ident(min(tableowner)) from pg_tables where schemaname = 'public'")"
# A run that stopped has added foreign keys back as NOT VALID. The target is empty (checked above), so validating them is instant.
unvalidated="$(tgt_admin_sql "select format('alter table %s validate constraint %I;', conrelid::regclass, conname)
  from pg_constraint where contype = 'f' and connamespace = 'public'::regnamespace and not convalidated")"
if [ -n "$unvalidated" ]; then
  tgt_admin_sql "set role $tgt_owner; $unvalidated" >/dev/null
  log "foreign keys of an earlier run validated on the empty target: $(printf '%s\n' "$unvalidated" | wc -l | tr -d ' ')"
fi
[ "$(src_admin_sql "select count(distinct tableowner) from pg_tables where schemaname = 'public'")" = "1" ] || die "the tables have more than one owner"
tables="$(src_admin_sql "select string_agg(format('%I.%I', schemaname, tablename), ', ' order by tablename)
  from pg_tables where schemaname = 'public' and tablename <> 'flyway_schema_history'")"

log "schema version $src_version on both sides, target empty, run $stamp"

# --- 2. Marker table, publication, helper schema on the target, Kafka Connect, consumer, connector ------------
started=1
# The marker table is the only object that the procedure puts on the source besides the publication and the slot: a row in it is
# an ordinary transaction, so it arrives in the order of the commits and marks the start and the end of the stream. The
# administrators create it as the owner of the tables, so that it can be in the publication.
# It also carries the probe of the lag (lib/measure.sh), like in I1 and I2.
source_marker_create "$owner"
src_admin_sql "set role $owner; create publication $publication for table $tables, migration.marker" >/dev/null
log "marker table and publication $publication on the source"

# The position of the consumer and the like (the schema is a copy of the one of the consumer), created by the administrators.
tgt_admin_sql "$(cat "$here/lib/i3-target-schema.sql")
  grant usage on schema migration to \"$CONSUMER_PG_USER\";
  grant select, insert, update, delete on migration.apply_state, migration.applied_tx, migration.snapshot_state to \"$CONSUMER_PG_USER\";
  grant select on migration.target_writes to \"$CONSUMER_PG_USER\";
  grant select, insert on migration.marker to \"$CONSUMER_PG_USER\";" >/dev/null
log "schema migration on the target"

if [ "$DROP_SELF_FKS" = "1" ]; then
  self_filter="contype = 'f' and conrelid = confrelid and connamespace = 'public'::regnamespace"
  selffk_restore="$(tgt_admin_sql "select format('alter table %s add constraint %I %s not valid;', conrelid::regclass, conname, pg_get_constraintdef(oid)) from pg_constraint where $self_filter")"
  selffk_validate="$(tgt_admin_sql "select format('alter table %s validate constraint %I;', conrelid::regclass, conname) from pg_constraint where $self_filter")"
  selffk_drop="$(tgt_admin_sql "select format('alter table %s drop constraint %I;', conrelid::regclass, conname) from pg_constraint where $self_filter")"
  if [ -n "$selffk_drop" ]; then
    tgt_admin_sql "set role $tgt_owner; $selffk_drop" >/dev/null
    log "self-referencing foreign keys of the target dropped for the snapshot: $(printf '%s\n' "$selffk_drop" | wc -l | tr -d ' ')"
  else
    selffk_restore=""
  fi
fi

connect_scale 1
connect_delete_orphans
delete_orphan_topics
consumer_start "$consumer_run" "$prefix"

event "$run" anfangskopie_start "$variant: source connector created, snapshot"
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
    "snapshot.select.statement.overrides": "public.folder,public.message",
    "snapshot.select.statement.overrides.public.folder": "SELECT * FROM public.folder ORDER BY id",
    "snapshot.select.statement.overrides.public.message": "SELECT * FROM public.message ORDER BY id",
    "provide.transaction.metadata": "true",
    "notification.enabled.channels": "sink", "notification.sink.topic.name": ($prefix + ".notifications"),
    "tombstones.on.delete": "false",
    "heartbeat.interval.ms": "10000",
    "heartbeat.action.query": "INSERT INTO migration.marker (name) VALUES (\u0027heartbeat\u0027)",
    "topic.creation.default.replication.factor": "3", "topic.creation.default.partitions": "6",
    "topic.creation.groups": "ordered",
    "topic.creation.ordered.include": ($prefix + "\\.(transaction|notifications)"),
    "topic.creation.ordered.partitions": "1", "topic.creation.ordered.replication.factor": "3",
    "key.converter": "org.apache.kafka.connect.json.JsonConverter", "key.converter.schemas.enable": "false",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter", "value.converter.schemas.enable": "false",
    "tasks.max": "1"
  }')"
connect_api PUT "/connectors/$source_connector/config" "$source_config" >/dev/null
connector_wait_running "$source_connector"
log "source connector $source_connector runs"
wal_sampler_start "$slot"

# --- 3. Snapshot, start marker, small lag ---------------------------------------------------------------------
log "waiting for the snapshot (the source keeps taking writes)"
start="$(now_s)"
start_marker=""
small=0
while :; do
  sleep "$POLL_SECONDS"
  connector_check "$source_connector"
  consumer_check_not_failed
  # The start marker goes in as soon as the consumer has the first row of the snapshot: Debezium takes its snapshot before it
  # reads the first table, so the marker is committed after the point of the snapshot. Transactions before it are applied
  # in tolerant mode (the snapshot may be ahead), the ones after it strictly.
  if [ -z "$start_marker" ] && [ "$(consumer_field '.snapshot_started')" = "true" ]; then
    src_admin_sql "set role $owner; insert into migration.marker (name) values ('start')" >/dev/null
    start_marker=1
    log "start marker inserted"
    # The probe starts here, not with the connector: a row of migration.marker from before the point of the snapshot would come as an
    # event of the snapshot, outside a transaction of the source, which the consumer reads only for the tables of the application.
    probe_start "$owner"
  fi
  IFS='|' read -r wal_status lag retained <<<"$(slot_sample)"
  record "${wal_status:-}" "${lag:--1}" "${retained:--1}"
  phase="$(consumer_field '.phase')"
  lag_ms="$(consumer_field '.consumer_lag_ms')"
  if [ -n "$selffk_restore" ] && [ "$phase" = "STREAM" ]; then
    # The snapshot is in the target: the foreign keys come back (checked for every new row at once) and are validated for the old ones.
    t_selffk="$(now_s)"
    tgt_admin_sql "set role $tgt_owner; $selffk_restore $selffk_validate" >/dev/null || die "the self-referencing foreign keys do not validate: the snapshot of a table has rows without their parent"
    selffk_restore=""
    note selffk_validierung_s "$(($(now_s) - t_selffk))"
  fi
  applied="$(consumer_field '.snapshot_rows_applied | add // 0')"
  log "consumer ${phase:-?}, snapshot rows $applied, lag ${lag_ms:--1} ms, slot ${wal_status:-none}, held back ${retained:--1} B"
  if [ "$phase" = "STREAM" ] && [ "$(consumer_marker_applied start)" = "true" ] && [ -n "$lag_ms" ] && [ "$lag_ms" -le "$LAG_MS" ]; then
    small=$((small + 1))
  else
    small=0
  fi
  [ "$small" -ge 2 ] && break
  [ $(($(now_s) - start)) -lt "$LAG_TIMEOUT" ] || die "the snapshot and the consumer did not catch up in $LAG_TIMEOUT s"
done
event "$run" anfangskopie_ende "snapshot, start marker and a lag of $lag_ms ms: $(($(now_s) - t_copy)) s"

# --- 3b. K4 in the middle of the run -------------------------------------------------------------------------------
# The consumer applies whole transactions, so at any moment of the stream the target has no foreign key violation (K4). One transaction
# of the check sees one state, whatever the consumer applies meanwhile.
t_k4="$(now_s)"
fk_mid="$(tgt_fk_violations)" || die "the check for foreign key violations of the target failed"
note k4_fk_verletzungen_mitte "$fk_mid"
log "K4 in the middle of the stream: $fk_mid foreign key violations on the target ($(($(now_s) - t_k4)) s)"

# --- 3c. Ongoing replication, then an abort if it is asked for (B2) ---------------------------------------------
i3_poll() {
  IFS='|' read -r wal_status lag retained <<<"$(slot_sample)"
  record "${wal_status:-}" "${lag:--1}" "${retained:--1}"
  connector_check "$source_connector"
  consumer_check_not_failed
}
hold_ongoing_replication i3_poll
abort_if_requested after_hold "$variant"

# --- 4. The end of the stream -------------------------------------------------------------------------------------

# drain_and_end: wait until the mailbox service has no write transaction open on the source (a request that has passed the freeze filter
# may still be writing: twice in a row, a second apart; the reads go on and do not count), then insert the end marker and wait until the
# consumer has applied it. Everything that was committed before the marker has been applied then. Sets $start for the timeouts.
drain_and_end() {
  local idle=0 frozen_note="$1"
  start="$(now_s)"
  while [ "$idle" -lt 2 ]; do
    [ "$(src_admin_sql "select count(*) from pg_stat_activity where usename = '$owner_name' and backend_xid is not null")" = "0" ] && idle=$((idle + 1)) || idle=0
    [ $(($(now_s) - start)) -lt "$CATCHUP_TIMEOUT" ] || die "the mailbox service still has write transactions open after $CATCHUP_TIMEOUT s ($frozen_note)"
    sleep 1
  done
  src_admin_sql "set role $owner; insert into migration.marker (name) values ('end')" >/dev/null
  log "end marker inserted $(($(now_s) - t_freeze)) s after the freeze"
  while [ "$(consumer_marker_applied end)" != "true" ]; do
    consumer_check_not_failed
    [ $(($(now_s) - start)) -lt "$CATCHUP_TIMEOUT" ] || die "the consumer did not apply the end marker in $CATCHUP_TIMEOUT s ($frozen_note)"
    sleep 1
  done
  IFS='|' read -r wal_status lag retained <<<"$(slot_sample)"
  record "${wal_status:-}" "${lag:--1}" "${retained:--1}"
}

if [ "$variant" = "i3a" ]; then
  # The session that exports the snapshot of the target for the checks: opened now, so that only the export is part of the downtime.
  # The token for every call until the switch is taken now as well, so that no call inside the freeze asks az.
  pg_token_refresh
  snapshot_session_open
  probe_stop
  t_freeze="$(now_s)"
  SOURCE_FROZEN=1
  write_freeze "$SRC_MAILBOX_URL" true 10
  event "$run" schreibstopp "i3a: writes refused until the router points to the target"
  drain_and_end "not switched, the freeze of the source is lifted on exit"
  event "$run" lag_null "i3a: the consumer has applied the end marker, $(($(now_s) - t_freeze)) s after the freeze"

  # --- 5. Sequences, check, switch ---------------------------------------------------------------------------
  # The consumer does not move the values of the sequences: copy them now that nothing is written.
  log "copying the values of the sequences"
  setvals="$(src_sql "select format('select setval(%L, %s, true);', quote_ident(schemaname) || '.' || quote_ident(sequencename), last_value)
    from pg_sequences where schemaname = 'public' and last_value is not null")"
  [ -z "$setvals" ] || tgt_admin_sql "$setvals" >/dev/null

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

  # The state at the end of the migration, for the checks: after the switch the application writes to the target.
  snapshot_export || die "the snapshot of the target could not be exported (not switched, the freeze of the source is lifted on exit)"
  log "snapshot $snapshot_id of the target exported"

  event "$run" umschalten_start "router to the target"
  router_switch target
  ROUTER_SWITCHED=1
  event "$run" umschalten_ende "answers carry X-Database: target"
  log "downtime of the writes: $(($(now_s) - t_freeze)) s (from the write freeze to the router switch)"
else
  # --- 4b. Prepare the flip: sequences ahead, triggers, "the target leads" ----------------------------------------
  # No write freeze: the router flips while both sides are written. The sequences of the target go ahead of the source by a margin that
  # is larger than the ids the source hands out until the end of the drain. The triggers record every row that the application
  # writes on the target, so that the consumer skips the late events of those rows (the target wins).
  # The token for every call until the end of the cutover, so that no call between the flip and the drop of the triggers asks az.
  pg_token_refresh
  log "preparing the flip: the sequences of the target $SEQ_MARGIN ahead of the source, triggers for the rows of the application"
  ahead="$(src_sql "select format('select setval(%L, %s, true);', quote_ident(schemaname) || '.' || quote_ident(sequencename), last_value + $SEQ_MARGIN)
    from pg_sequences where schemaname = 'public' and last_value is not null")"
  [ -z "$ahead" ] || tgt_admin_sql "$ahead" >/dev/null
  triggers="$(tgt_admin_sql "$(target_trigger_sql "$CONSUMER_PG_USER")")"
  [ -n "$triggers" ] || die "no triggers to create on the target"
  # The owner of the tables creates the triggers: it needs USAGE on the schema of the function (the schema belongs to the admin).
  tgt_admin_sql "grant usage on schema migration to $tgt_owner; set role $tgt_owner; $triggers" >/dev/null
  log "triggers on the tables of the target: $(printf '%s\n' "$triggers" | wc -l | tr -d ' ')"

  consumer_target_leads || die "the consumer does not take POST /target-leads"
  start="$(now_s)"
  while [ "$(consumer_mode_is TARGET_LEADS)" != "true" ]; do
    consumer_check_not_failed
    [ $(($(now_s) - start)) -lt "$FLIP_TIMEOUT" ] || die "the consumer did not switch to TARGET_LEADS in $FLIP_TIMEOUT s"
    sleep 1
  done
  log "the consumer applies late transactions of the source as TARGET_LEADS"

  # The flip waits for a small lag: the longer the rows that the source has written are on their way, the more likely a request on the
  # target refers to a row that is not there yet. The number of failed requests of the run is the measure of that window.
  small=0
  start="$(now_s)"
  while [ "$small" -lt 2 ]; do
    consumer_check_not_failed
    lag_ms="$(consumer_field '.consumer_lag_ms')"
    if [ -n "$lag_ms" ] && [ "$lag_ms" -le "$FLIP_LAG_MS" ]; then small=$((small + 1)); else small=0; fi
    [ "$small" -ge 2 ] && break
    [ $(($(now_s) - start)) -lt "$FLIP_TIMEOUT" ] || die "the lag of the consumer did not drop to $FLIP_LAG_MS ms in $FLIP_TIMEOUT s"
    sleep 1
  done
  note lag_beim_umschalten_ms "$lag_ms"

  probe_stop
  t_flip="$(now_s)"
  event "$run" umschalten_start "router to the target, the source is written until it is frozen"
  router_switch target
  ROUTER_SWITCHED=1
  event "$run" umschalten_ende "answers carry X-Database: target"

  # A request that is still on its way to the source gets a 503 now; what the source has committed already arrives through the stream.
  t_freeze="$(now_s)"
  SOURCE_FROZEN=1
  write_freeze "$SRC_MAILBOX_URL" true 10
  event "$run" schreibstopp "i3b: the source refuses writes, $((t_freeze - t_flip)) s after the flip"
  drain_and_end "the source is frozen, the router points to the target"
  event "$run" lag_null "i3b: the consumer has applied the end marker, $(($(now_s) - t_freeze)) s after the freeze of the source"
  t_end="$(now_s)"
  log "the target has led for $((t_end - t_flip)) s"

  # --- 4c. End of the cutover (decision C1, section 4.2 of docs/i3-design.md) -------------------------------------------------------
  # Every change of the source is in the target now. The triggers change the tables of the application, so they go now (R2), not at the
  # cleanup. First a snapshot of the target is exported: every write of the application up to it is in target_writes of the snapshot,
  # because the triggers were still there, and the checks below read that snapshot, so the writes after the drop are not seen at all.
  snapshot_export || die "the snapshot of the target could not be exported"
  log "snapshot $snapshot_id of the target exported, the session stays open until the checks are done"
  triggers_drop "$tgt_owner" || die "the triggers of 3b are still on the target after $TRIGGER_DROP_TRIES attempts: R2 is not met, the run counts as failed"
  event "$run" trigger_entfernt "i3b: snapshot exported, triggers dropped in $trigger_drop_attempts attempt(s) and $trigger_drop_ms ms in the database, $(($(now_s) - t_end)) s after the end marker"
  note trigger_entfernt_s "$(($(now_s) - t_end))"
  note trigger_drop_ms "$trigger_drop_ms"
  note trigger_drop_versuche "$trigger_drop_attempts"
fi

# Every probe row has arrived with the end marker.
marker_arrivals_collect

# --- 5b. What the run costs and finds ----------------------------------------------------------------------------
# Every read of the target happens in the exported snapshot: the application writes there since the switch.
note uebersprungen_vor_start "$(consumer_field '.skipped_before_start')"
fk_end="$(tgt_fk_violations "$snapshot_id")" || die "the check for foreign key violations of the target failed"
note k4_fk_verletzungen_ende "$fk_end"
log "foreign key violations on the target at the end: $fk_end"
if [ "$variant" = "i3b" ]; then
  # What the design counts for the cutover without a freeze (section 4.2, 5): events skipped because the application wrote the row on the
  # target, events that violated a constraint, the rows of target_writes, and the mailboxes whose counters are not what the messages add up
  # to (on the source after the drain that is the state before, on the target the difference is the lost updates of last-writer-wins).
  note konflikte_uebersprungen "$(consumer_field '.skipped_conflicts')"
  note konflikte_verletzt "$(consumer_field '.skipped_violations')"
  note target_writes_zeilen "$(tgt_in_snapshot "select count(*) from migration.target_writes" "$TGT_PG_ADMIN")"
  dev_src="$(src_sql "$COUNTER_DEVIATIONS_SQL")"
  dev_tgt="$(tgt_in_snapshot "$COUNTER_DEVIATIONS_SQL")"
  note zaehler_abweichungen_quelle "$dev_src"
  note zaehler_abweichungen_ziel "$dev_tgt"
  note zeilen_quelle "$(src_sql "$ROW_COUNTS_SQL")"
  note zeilen_ziel "$(tgt_in_snapshot "$ROW_COUNTS_SQL")"
  log "counters off: source $dev_src, target $dev_tgt mailboxes; the target has rows that the source does not have (written there after the flip)"

fi
# K1 and K2: the consistency check of the administration service in the exported snapshot; in 3b without the rows that the application
# wrote on the target (excludeTargetWrites). The source needs no snapshot: it is frozen.
if [ "$variant" = "i3b" ]; then consistency_check true; else consistency_check false; fi
snapshot_close

# --- 6. Remove the run (the trap does it too, if something above fails) -----------------------------------
cleanup_run
started=""
