#!/usr/bin/env bash
# Iteration 0: migration with dump and restore, offline.
#
#   freeze the writes of the source  ->  pg_dump | pg_restore (a Job in the TARGET cluster)
#   ->  check the copy, export a snapshot of the target  ->  switch the router to the target  ->  consistency check of the
#   administration service in that snapshot (K1, K2; the application writes to the target after the switch)
#
# The data path (dump -> restore) runs inside the TARGET cluster, so that 10 GB do not travel
# through the Mac and the tailnet. The Mac only steers: freeze, Job, router.
#
# Usage: i0-dump-restore.sh [RUN_ID]      RUN_ID is a load run of the administration service
#                                         (the phases go into its events.csv), or empty.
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

run="${1:-}"
job="i0-restore-$(date -u +%Y%m%d-%H%M%S)"

# --- 1. Preconditions: fail before anything is frozen --------------------------------------
log "checking the preconditions"

[ "$(router_active)" = "source" ] || die "the router does not point to the source"

src_version="$(src_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
tgt_version="$(tgt_sql "select coalesce(max(version::int),0) from flyway_schema_history where success")"
[ "$src_version" = "$tgt_version" ] || die "schema versions differ (source $src_version, target $tgt_version)"

tgt_counts="$(tgt_sql "$ROW_COUNTS_SQL")"
printf '%s' "$tgt_counts" | tr ',' '\n' | grep -v '=0$' >/dev/null && \
  die "the target has rows ($tgt_counts): reset it first (POST /resets with RESET $TGT_ALIAS)"

# The role of the restore needs INSERT on the tables and UPDATE on the sequences (setval).
missing="$(tgt_sql "
  select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace
  where n.nspname = 'public'
    and ((c.relkind = 'r' and c.relname <> 'flyway_schema_history' and not has_table_privilege(c.oid, 'INSERT'))
      or (c.relkind = 'S' and not has_sequence_privilege(c.oid, 'UPDATE')))")"
[ "$missing" = "0" ] || die "the role '$TGT_PG_USER' lacks rights on $missing objects of the target"

log "schema version $src_version on both sides, target empty, rights fine"

# The session that exports the snapshot of the target for the checks (lib/checks.sh) must not stay open, whatever happens.
# A run that ends before the switch lifts the freeze again (B2: the source stays leading).
i0_exit() {
  snapshot_close
  unfreeze_if_not_switched i0
}
trap 'exit 143' TERM INT
trap i0_exit EXIT
# A token for the freeze and for the Job of the copy (the Job signs in once at its start).
pg_token_refresh 3000
snapshot_session_open

# --- 2. Write freeze --------------------------------------------------------------------------
t_freeze="$(now_s)"
SOURCE_FROZEN=1
write_freeze "$SRC_MAILBOX_URL" true 30
event "$run" schreibstopp "i0: offline, writes refused until the target answers"

# --- 3. Dump and restore as a Job in the TARGET cluster ---------------------------------------
event "$run" anfangskopie_start "pg_dump | pg_restore, data only"
t_copy="$(now_s)"

log "starting the Job $job in $TGT_CONTEXT/$JOB_NAMESPACE"
# The tokens live in a Secret that exists for the time of the Job (valid for about an hour,
# the copy of 10 GB must take less: it is checked below). They go through stdin only.
src_token="$(pg_token)"
tgt_token="$(pg_token)"
kubectl --context "$TGT_CONTEXT" apply -f - >/dev/null <<EOF
apiVersion: v1
kind: Secret
metadata:
  name: $job
  namespace: $JOB_NAMESPACE
stringData:
  src-token: "$src_token"
  tgt-token: "$tgt_token"
---
apiVersion: batch/v1
kind: Job
metadata:
  name: $job
  namespace: $JOB_NAMESPACE
spec:
  backoffLimit: 0
  ttlSecondsAfterFinished: 86400
  template:
    spec:
      restartPolicy: Never
      securityContext:
        runAsNonRoot: true
        runAsUser: 70
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: copy
          image: $PG_IMAGE
          securityContext:
            allowPrivilegeEscalation: false
            capabilities:
              drop: ["ALL"]
          env:
            - name: SRC_TOKEN
              valueFrom: {secretKeyRef: {name: $job, key: src-token}}
            - name: TGT_TOKEN
              valueFrom: {secretKeyRef: {name: $job, key: tgt-token}}
          command: ["sh", "-ec"]
          args:
            - |
              # Data only: the schema, the grants and the owners are the ones of Flyway and
              # Terraform and stay. pg_dump puts the values of the sequences into the data.
              # One transaction: the target has all rows or none.
              PGPASSWORD="\$SRC_TOKEN" PGSSLMODE=require pg_dump \\
                  -h "$SRC_PG_HOST" -U "$SRC_PG_USER" -d "$PG_DATABASE" \\
                  --format=custom --data-only --no-owner --no-privileges \\
                  --exclude-table=flyway_schema_history \\
                | PGPASSWORD="\$TGT_TOKEN" PGSSLMODE=require pg_restore \\
                  -h "$TGT_PG_HOST" -U "$TGT_PG_USER" -d "$PG_DATABASE" \\
                  --data-only --no-owner --no-privileges --single-transaction --exit-on-error
              echo "copy finished"
          resources:
            requests: {cpu: 250m, memory: 256Mi}
            limits: {memory: 1Gi}
EOF

# Wait for the end of the Job, whichever it is.
status=""
while [ -z "$status" ]; do
  sleep 5
  status="$(kubectl --context "$TGT_CONTEXT" -n "$JOB_NAMESPACE" get job "$job" \
    -o jsonpath='{range .status.conditions[*]}{.type}={.status} {end}' \
    | tr ' ' '\n' | sed -nE 's/^(Complete|Failed)=True$/\1/p')"
done
kubectl --context "$TGT_CONTEXT" -n "$JOB_NAMESPACE" delete secret "$job" >/dev/null

if [ "$status" != "Complete" ]; then
  kubectl --context "$TGT_CONTEXT" -n "$JOB_NAMESPACE" logs "job/$job" --tail=40 >&2 || true
  event "$run" abbruch "i0: the copy failed, the source stays frozen"
  die "the copy Job failed (the freeze of the source is lifted on exit)"
fi
event "$run" anfangskopie_ende "copy took $(($(now_s) - t_copy)) s"

# Without replication there is no lag: the copy is complete by construction.
event "$run" lag_null "i0: no replication, the dump is the whole state"

# --- 4. Check the copy before the traffic goes there -------------------------------------------
log "counting the rows on both sides"
src_counts="$(src_sql "$ROW_COUNTS_SQL")"
tgt_counts="$(tgt_sql "$ROW_COUNTS_SQL")"
[ "$src_counts" = "$tgt_counts" ] || {
  log "source: $src_counts"
  log "target: $tgt_counts"
  event "$run" abbruch "i0: the row counts differ"
  die "the row counts differ, not switching"
}
log "row counts equal: $src_counts"

# The state at the end of the migration, for the consistency check: after the switch the application writes to the target.
snapshot_export || die "the snapshot of the target could not be exported (not switched, the freeze of the source is lifted on exit)"
log "snapshot $snapshot_id of the target exported"

# --- 5. Switch ---------------------------------------------------------------------------------
event "$run" umschalten_start "router to the target"
router_switch target
ROUTER_SWITCHED=1
event "$run" umschalten_ende "answers carry X-Database: target"

log "downtime of the writes: $(($(now_s) - t_freeze)) s (from the write freeze to the router switch)"

# --- 6. K1 and K2: the consistency check in the exported snapshot (the source needs none: it is frozen) -----------
consistency_check false
snapshot_close
