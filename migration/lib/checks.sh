#!/usr/bin/env bash
# Checks on the target that the scripts of iteration 3 run in the middle of a run and at its end. Source it after lib/common.sh.
# Works with bash 3.2.

# The SELECT (as text) that counts, for every foreign key of the schema public, the rows of the child table that have no parent
# row (MATCH SIMPLE: a row with a NULL in a column of the key is not checked). Built from the catalog, so it needs no list of tables.
# shellcheck disable=SC2034 # used by the functions below
FK_CHECK_BUILDER_SQL="select coalesce(string_agg(format('select count(*) as n from %s c where %s and not exists (select 1 from %s p where %s)',
    con.conrelid::regclass, cols.not_null, con.confrelid::regclass, cols.joined), ' union all '), 'select 0::bigint as n')
  from pg_constraint con
  cross join lateral (
    select string_agg(format('c.%I is not null', a.attname), ' and ' order by k.ord) as not_null,
           string_agg(format('p.%I = c.%I', pa.attname, a.attname), ' and ' order by k.ord) as joined
    from unnest(con.conkey, con.confkey) with ordinality as k(attnum, fattnum, ord)
    join pg_attribute a on a.attrelid = con.conrelid and a.attnum = k.attnum
    join pg_attribute pa on pa.attrelid = con.confrelid and pa.attnum = k.fattnum) cols
  where con.contype = 'f' and con.connamespace = 'public'::regnamespace"

# tgt_fk_violations [SNAPSHOT_ID]: the number of rows of the target that violate a foreign key (K4). All queries run in one transaction that
# sees one state (repeatable read), so a transaction that the consumer applies while the check runs cannot show up as half. With a
# SNAPSHOT_ID (snapshot_export) that state is the exported snapshot. Prints the number.
tgt_fk_violations() {
  local query snapshot="${1:-}"
  query="$(tgt_sql "$FK_CHECK_BUILDER_SQL")" || return 1
  {
    printf 'begin isolation level repeatable read read only;\n'
    [ -z "$snapshot" ] || printf "set transaction snapshot '%s';\n" "$snapshot"
    printf 'select coalesce(sum(n), 0) from (%s) t;\ncommit;\n' "$query"
  } | psql_stdin "$TGT_PG_HOST" "$TGT_PG_USER"
}

# --- The snapshot of the target at the end of the migration (decision C1 of docs/i3-design.md, section 4.2) --------------------------------
# The checks read the target as it was when the migration ended, not later, when the application has written there. A session of the
# administrators on the target exports a snapshot (pg_export_snapshot) at that moment and stays open until the checks have read it: a
# snapshot can be imported only while the transaction that exported it lasts. I0 to I3a export inside the write freeze, after the drain
# and before the router switch (the source is frozen, so it needs no snapshot); 3b exports after the drain, just before its triggers are
# dropped. The psql of the session reads from a FIFO that this shell holds open on file descriptor 7 (bash 3.2 has no coproc).
snapshot_dir=""
snapshot_pid=""
snapshot_id=""

# snapshot_session_open: start the session (token, connection), without a transaction yet. The scripts that export inside the write
# freeze open it before the freeze, so that only the export itself (milliseconds) is part of the downtime.
snapshot_session_open() {
  local token
  [ -z "$snapshot_pid" ] || return 0
  token="$(pg_token)" || die "no token (az login?)"
  snapshot_dir="$(mktemp -d)"
  mkfifo "$snapshot_dir/in"
  PGPASSWORD="$token" PGSSLMODE=require psql -X -A -t -q -v ON_ERROR_STOP=1 \
    -h "$TGT_PG_HOST" -U "$TGT_PG_ADMIN" -d "$PG_DATABASE" -f - <"$snapshot_dir/in" >"$snapshot_dir/out" 2>"$snapshot_dir/err" &
  snapshot_pid=$!
  exec 7>"$snapshot_dir/in"
  # The transaction stays idle until the checks are done: a timeout of the server for idle transactions must not end it.
  printf "set idle_in_transaction_session_timeout = 0;\n" >&7
}

# snapshot_export: export the snapshot in the session (opened here if it is not open yet), set $snapshot_id. Fails if no id comes
# within 30 s.
snapshot_export() {
  local i
  snapshot_session_open
  if ! kill -0 "$snapshot_pid" 2>/dev/null; then
    log "the session that exports the snapshot has ended: $(head -c 400 "$snapshot_dir/err")"
    return 1
  fi
  (trap '' PIPE; printf "begin isolation level repeatable read;\nselect pg_export_snapshot();\n" >&7) 2>/dev/null || return 1
  for i in $(seq 1 300); do
    snapshot_id="$(grep -E '^[0-9A-F]+-[0-9A-F]+-[0-9]+$' "$snapshot_dir/out" | head -n 1 || true)"
    [ -z "$snapshot_id" ] || return 0
    if ! kill -0 "$snapshot_pid" 2>/dev/null; then
      log "the session that exports the snapshot has ended: $(head -c 400 "$snapshot_dir/err")"
      return 1
    fi
    sleep 0.1
  done
  log "no snapshot id from the exporting session in 30 s"
  return 1
}

# snapshot_close: end the exporting transaction and its session (also on an abort, from cleanup_run). Safe to call more than once.
snapshot_close() {
  local i
  [ -n "$snapshot_pid" ] || return 0
  if kill -0 "$snapshot_pid" 2>/dev/null; then
    # A psql that has ended in the meantime must not take this shell with it (SIGPIPE): the write happens in a subshell that ignores it.
    # \q as well: a process started later may have inherited descriptor 7, then psql would not see the end of its input.
    (trap '' PIPE; printf 'commit;\n\\q\n' >&7) 2>/dev/null || true
  fi
  exec 7>&-
  for i in $(seq 1 20); do
    kill -0 "$snapshot_pid" 2>/dev/null || break
    sleep 0.5
  done
  kill "$snapshot_pid" 2>/dev/null || true
  wait "$snapshot_pid" 2>/dev/null || true
  rm -rf "$snapshot_dir"
  snapshot_pid=""
  snapshot_dir=""
  snapshot_id=""
}

# consistency_check EXCLUDE_TARGET_WRITES: after the load has ended (await_end_of_load, lib/measure.sh), K1 and K2 (and K4, K5) with the
# consistency check of the administration service, on the target in
# the exported snapshot (targetSnapshot). EXCLUDE_TARGET_WRITES true (3b) leaves out the rows in migration.target_writes, which the role of the
# service (ADMIN_TGT_PG_USER) is granted to read here. Keeps konsistenz.csv in RUN_OUT, notes konsistenz_ergebnis and konsistenz_s. Does
# nothing if CONSISTENCY_CHECK is not 1. A check that fails (not one that finds deviations) ends the run.
: "${CONSISTENCY_CHECK:=1}"         # 1 runs the consistency check of the administration service in the exported snapshot
: "${CHECK_TIMEOUT:=3600}"          # waiting for that check, seconds (it reads both databases completely: minutes at 10 GB)
consistency_check() {
  local exclude="$1" t_check check check_id status result
  # After the load (lib/measure.sh): the check reads both databases completely and must not fall into the phase of operation on the target.
  await_end_of_load
  [ "$CONSISTENCY_CHECK" = "1" ] || return 0
  [ -n "$snapshot_id" ] || die "consistency_check: no snapshot exported"
  if [ "$exclude" = "true" ]; then
    tgt_admin_sql "grant usage on schema migration to \"$ADMIN_TGT_PG_USER\"; grant select on migration.target_writes to \"$ADMIN_TGT_PG_USER\"" >/dev/null
  fi
  t_check="$(now_s)"
  check="$(api POST "$ADMIN_URL/consistency-checks" "$(jq -nc --arg s "$SRC_ALIAS" --arg t "$TGT_ALIAS" --arg snap "$snapshot_id" --argjson x "$exclude" \
    '{sourceDatabase:$s, targetDatabase:$t, excludeTargetWrites:$x, targetSnapshot:$snap}')")" || die "the consistency check was not started"
  # A service without targetSnapshot would ignore the field and read a new snapshot of the target, with what the application wrote since.
  [ "$(printf '%s' "$check" | jq -r '.request.targetSnapshot // ""')" = "$snapshot_id" ] \
    || die "the administration service does not know targetSnapshot (deploy service-administration with lib-api-contracts v0.3.0)"
  check_id="$(printf '%s' "$check" | jq -r '.id')"
  log "consistency check $check_id in snapshot $snapshot_id"
  status="$(wait_status "$ADMIN_URL/consistency-checks/$check_id" '.status' '^(completed|failed)$' "$CHECK_TIMEOUT")"
  [ "$status" = "completed" ] || die "the consistency check failed: $(api GET "$ADMIN_URL/consistency-checks/$check_id" | jq -r '.error')"
  result="$(api GET "$ADMIN_URL/consistency-checks/$check_id" | jq -r '.result')"
  [ -z "${RUN_OUT:-}" ] || api GET "$ADMIN_URL/consistency-checks/$check_id/konsistenz.csv" >"$RUN_OUT/konsistenz.csv"
  note konsistenz_ergebnis "$result"
  note konsistenz_s "$(($(now_s) - t_check))"
  log "consistency check: $result ($(($(now_s) - t_check)) s)"
}

# consistency_check_preconditions: before anything is created, the role of the administration service exists in the target (only needed with
# EXCLUDE_TARGET_WRITES true, for the grant).
consistency_check_preconditions() {
  [ "$CONSISTENCY_CHECK" = "1" ] || return 0
  [ "$(tgt_admin_sql "select count(*) from pg_roles where rolname = '$ADMIN_TGT_PG_USER'")" = "1" ] \
    || die "the role $ADMIN_TGT_PG_USER of the administration service does not exist in the target (ADMIN_TGT_PG_USER)"
}

# tgt_in_snapshot SQL [USER]: run one SELECT on the target in the exported snapshot, as USER (default: the migration role). Prints the result.
tgt_in_snapshot() {
  [ -n "$snapshot_id" ] || die "tgt_in_snapshot: no snapshot exported"
  printf "begin isolation level repeatable read read only;\nset transaction snapshot '%s';\n%s;\ncommit;\n" "$snapshot_id" "$1" \
    | psql_stdin "$TGT_PG_HOST" "${2:-$TGT_PG_USER}"
}

# triggers_drop OWNER: drop the triggers of 3b (i3b_target_writes) on the target, as the owner of the tables. Each DROP TRIGGER takes
# SHARE ROW EXCLUSIVE on its table: it waits for the open write transactions of the application and holds new ones while it waits. With
# a short lock_timeout (TRIGGER_LOCK_TIMEOUT) a long transaction cannot queue every write behind the drop; the drop is tried again
# instead. Every statement is its own transaction, so at most one table is blocked at a time; a drop that times out does not stop the
# others of the attempt. Sets $trigger_drop_attempts and $trigger_drop_ms: the time of the drops measured in the database (clock_timestamp
# around them, in the session that runs them), lock waits and timed out attempts included, connections not. It is the time in which the
# drops could hold writes of the application. Fails if triggers are left after TRIGGER_DROP_TRIES attempts.
trigger_drop_attempts=0
trigger_drop_ms=0
triggers_drop() {
  local owner="$1" drops out err ms
  trigger_drop_attempts=0
  trigger_drop_ms=0
  err="$(mktemp)"
  while :; do
    drops="$(tgt_admin_sql "select format('drop trigger i3b_target_writes on %s;', tgrelid::regclass)
      from pg_trigger where tgname = 'i3b_target_writes'")" || { rm -f "$err"; return 1; }
    [ -n "$drops" ] || { rm -f "$err"; return 0; }
    [ "$trigger_drop_attempts" -lt "$TRIGGER_DROP_TRIES" ] || { rm -f "$err"; return 1; }
    trigger_drop_attempts=$((trigger_drop_attempts + 1))
    out="$(printf "%s\nset role %s;\nset lock_timeout = '%s';\n%s\n%s\n%s\n" \
      '\set ON_ERROR_STOP off' "$owner" "$TRIGGER_LOCK_TIMEOUT" \
      'select extract(epoch from clock_timestamp()) as t0 \gset' "$drops" \
      'select round((extract(epoch from clock_timestamp()) - :t0) * 1000)::bigint;' \
      | psql_stdin "$TGT_PG_HOST" "$TGT_PG_ADMIN" 2>"$err")" || true
    ms="$(printf '%s\n' "$out" | grep -E '^[0-9]+$' | tail -n 1 || true)"
    [ -z "$ms" ] || trigger_drop_ms=$((trigger_drop_ms + ms))
    if [ -s "$err" ]; then
      log "dropping the triggers, attempt $trigger_drop_attempts (${ms:-?} ms): $(head -c 300 "$err")"
      sleep 1
    fi
  done
}

# The mailboxes whose counters (message_count, unread_count, used_bytes) are not what the messages of the mailbox add up to. The
# service changes the counters in the transaction of the message, so on the source after a commit this number is 0 (or the same as
# at the start). On the target after a cutover without a write freeze, every mailbox that both sides have changed in the window
# can have lost an update (last writer wins per row, section 4.2 of docs/i3-design.md).
# shellcheck disable=SC2034 # used by the scripts of iteration 3
COUNTER_DEVIATIONS_SQL="select count(*) from mailbox mb where
    mb.message_count <> (select count(*) from message m where m.user_id = mb.user_id)
    or mb.unread_count <> (select count(*) from message m where m.user_id = mb.user_id and not m.is_read)
    or mb.used_bytes <> (select coalesce(sum(m.size_bytes), 0) from message m where m.user_id = mb.user_id)"

# target_trigger_sql CONSUMER_SESSION_USER: the SELECT (as text) that gives one CREATE TRIGGER statement per table of the schema public: a row
# trigger that writes (table, key) to migration.target_writes for every row that the application writes (cutover without a write freeze).
# The first argument of the function is the session user of the consumer, for which it does nothing, then the key columns of the table.
target_trigger_sql() {
  cat <<SQL
select format('create trigger i3b_target_writes after insert or update or delete on %s for each row execute function migration.record_target_write(%L, %s);',
    c.oid::regclass, '$1', k.keys)
  from pg_class c
  cross join lateral (
    select string_agg(quote_literal(a.attname), ', ' order by array_position(i.indkey::int[], a.attnum::int)) as keys
    from pg_index i join pg_attribute a on a.attrelid = i.indrelid and a.attnum = any(i.indkey)
    where i.indrelid = c.oid and i.indisprimary) k
  where c.relnamespace = 'public'::regnamespace and c.relkind = 'r' and c.relname <> 'flyway_schema_history'
SQL
}
