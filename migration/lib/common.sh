#!/usr/bin/env bash
# Shared functions of the migration scripts. Source it, do not run it.
# Works with bash 3.2 (the one of macOS).

# ---------------------------------------------------------------------------------------------
# Configuration: every value can be set in the environment.
# ---------------------------------------------------------------------------------------------

# The two environments. The servers are reached by IP (the private DNS zones are not linked
# across the peering), from the Mac through the tailnet, from the Job through the peering.
: "${SRC_PG_HOST:=10.10.2.4}"
: "${TGT_PG_HOST:=10.20.2.4}"
: "${PG_DATABASE:=mailbox}"

# The Entra group roles that sign in for the migration (tf-az-proto-source, tf-az-proto-target).
: "${SRC_PG_USER:=PostgreSQL migration PROTO SOURCE}"
: "${TGT_PG_USER:=PostgreSQL migration PROTO TARGET}"

# The native role for replication connections in the source (tf-az-proto-source, postgresql-replication.tf): a
# replication connection cannot sign in with an Entra token. Its password is a secret of the Key Vault of PROTO SOURCE.
: "${SRC_REPL_USER:=migration_repl}"
: "${SRC_KEY_VAULT:=kv-protosource-00000002}"
: "${SRC_REPL_SECRET:=postgresql-replication-password}"

# The administrators (Entra groups, tf-entra-id): they create the publication (as the owner of the tables, by
# SET ROLE) and the subscription (member of pg_create_subscription), which the migration roles must not do.
: "${SRC_PG_ADMIN:=PostgreSQL admins PROTO SOURCE}"
: "${TGT_PG_ADMIN:=PostgreSQL admins PROTO TARGET}"

# The services, by their own host names (not through the router).
: "${SRC_MAILBOX_URL:=https://mailbox.proto-source.seschiessl.de/api/v1}"
: "${TGT_MAILBOX_URL:=https://mailbox.proto-target.seschiessl.de/api/v1}"
: "${ADMIN_URL:=https://administration.proto-source.seschiessl.de/api/v1}"

# What the load generator (a pod in PROTO SOURCE) calls: the stable address of the router.
: "${ROUTER_URL:=http://migration-router.migration-router.svc/api/v1}"

# Aliases of the databases in the administration service.
: "${SRC_ALIAS:=source}"
: "${TGT_ALIAS:=target}"

# The role with which the administration service of ADMIN_URL (in PROTO SOURCE) signs in to the target: the name of its identity
# (administration_peer in tf-az-proto-target). The consistency check of 3b needs it to read migration.target_writes.
: "${ADMIN_TGT_PG_USER:=id-administration-proto-source-gerwestce-001}"

# The servers in Azure (for meta.txt of a series and the free storage at the start of a run): subscription (prefix of its id), resource
# group, name.
: "${SRC_SERVER_AZ:=00000002|rg-proto-source-gerwestce|psql-proto-source-00000002}"
: "${TGT_SERVER_AZ:=00000006|rg-proto-target-gerwestce|psql-proto-target-00000006}"

# Kubernetes contexts. The router lives in SOURCE, the data path of I0 runs in TARGET.
: "${SRC_CONTEXT:=aks-proto-source-gerwestce}"
: "${TGT_CONTEXT:=aks-proto-target-gerwestce}"
: "${JOB_NAMESPACE:=migration-jobs}"

# The image of the data path. The major version is the one of the servers.
: "${PG_IMAGE:=postgres:18-alpine@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71}"

# Where the results of a run are collected.
: "${RESULTS_DIR:=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/results}"

# ---------------------------------------------------------------------------------------------
# Output
# ---------------------------------------------------------------------------------------------

log() { printf '%s  %s\n' "$(date -u +%H:%M:%S)" "$*" >&2; }
die() { log "ERROR: $*"; exit 1; }

need() {
  local tool
  for tool in "$@"; do
    command -v "$tool" >/dev/null 2>&1 || die "'$tool' is not installed"
  done
}

# ---------------------------------------------------------------------------------------------
# Time: the events are stamped by the administration service, the durations here by this clock.
# ---------------------------------------------------------------------------------------------

now_s() { date +%s; }

# ---------------------------------------------------------------------------------------------
# Entra token for PostgreSQL. It is tenant wide, so the same one signs in to both servers (the
# signed-in user has to be in the groups). It never goes to the output or to an argument list.
#
# The token is kept in a shell variable that is not exported: every psql call runs in a command
# substitution, which is a copy of the main shell and sees it, but no other program gets it in its
# environment. Asking az for every call cost about 0.7 s (measured on 26.11.2026: 860 ms per call
# against 180 ms with the token at hand), and the scripts make several calls inside the write
# freeze, so that time was in the measured downtime. pg_token_refresh in the main shell keeps it
# valid; a call in a command substitution cannot store a new one, so it asks az when the kept one
# is too old (correct, only slower).
# ---------------------------------------------------------------------------------------------

PG_TOKEN=""
PG_TOKEN_EXPIRES=0

# pg_token_refresh [SECONDS]: in the main shell, not in $(...): get a new token unless the kept one is valid for at least SECONDS more
# (default 1800). The scripts call it at the start and before the write freeze, so that no call inside the freeze asks az.
pg_token_refresh() {
  local min="${1:-1800}" out
  [ $((PG_TOKEN_EXPIRES - $(now_s))) -lt "$min" ] || return 0
  out="$(az account get-access-token --resource-type oss-rdbms --query '[accessToken, expires_on]' -o tsv)" || die "no token (az login?)"
  PG_TOKEN="$(printf '%s\n' "$out" | sed -n 1p)"
  PG_TOKEN_EXPIRES="$(printf '%s\n' "$out" | sed -n 2p)"
  case "$PG_TOKEN_EXPIRES" in '' | *[!0-9]*) die "az gave no expiry for the token" ;; esac
  # az hands out its own cached token until 5 minutes before it expires, so a new one can be shorter than asked for; pg_token then
  # asks az again when it is too old.
  [ $((PG_TOKEN_EXPIRES - $(now_s))) -ge "$min" ] || log "the token from az is valid for $((PG_TOKEN_EXPIRES - $(now_s))) s"
}

# pg_token: the kept token if it is valid for at least 2 more minutes, else a new one from az.
pg_token() {
  if [ $((PG_TOKEN_EXPIRES - $(now_s))) -gt 120 ]; then
    printf '%s\n' "$PG_TOKEN"
  else
    az account get-access-token --resource-type oss-rdbms --query accessToken -o tsv
  fi
}

# psql_as HOST USER SQL: run one statement, print the plain result.
psql_as() {
  local host="$1" user="$2" sql="$3" token
  token="$(pg_token)" || die "no token (az login?)"
  PGPASSWORD="$token" PGSSLMODE=require psql -X -A -t -q -v ON_ERROR_STOP=1 \
    -h "$host" -U "$user" -d "$PG_DATABASE" -c "$sql"
}

# The password of the replication role: it goes into the connection string of the subscription, never to the output.
repl_password() {
  az keyvault secret show --vault-name "$SRC_KEY_VAULT" --name "$SRC_REPL_SECRET" --query value -o tsv
}

# src_drop_slot SLOT: drop a replication slot of the source that nobody reads. Only a role with REPLICATION may: the administrators
# cannot (ERROR: must be superuser or replication role to use replication slots), migration_repl can.
src_drop_slot() {
  PGPASSWORD="$(repl_password)" PGSSLMODE=require psql -h "$SRC_PG_HOST" -U "$SRC_REPL_USER" -d "$PG_DATABASE" -At \
    -c "select pg_drop_replication_slot(slot_name) from pg_replication_slots where slot_name = '$1' and not active" >/dev/null
}

# psql_stdin HOST USER: run the SQL from stdin. For statements that contain a token: the argument list
# of a process is visible to other processes, stdin is not.
psql_stdin() {
  local host="$1" user="$2" token
  token="$(pg_token)" || die "no token (az login?)"
  PGPASSWORD="$token" PGSSLMODE=require psql -X -A -t -q -v ON_ERROR_STOP=1 \
    -h "$host" -U "$user" -d "$PG_DATABASE" -f -
}

src_sql() { psql_as "$SRC_PG_HOST" "$SRC_PG_USER" "$1"; }
tgt_sql() { psql_as "$TGT_PG_HOST" "$TGT_PG_USER" "$1"; }
src_admin_sql() { psql_as "$SRC_PG_HOST" "$SRC_PG_ADMIN" "$1"; }
tgt_admin_sql() { psql_as "$TGT_PG_HOST" "$TGT_PG_ADMIN" "$1"; }

# Exact row counts per table as "table=n,table=n" (the statistics of pg_stat are not exact enough).
# The same text on both sides means the same number of rows in every table.
# shellcheck disable=SC2034 # used by the scripts that source this file
ROW_COUNTS_SQL="select string_agg(relname || '=' || n, ',' order by relname) from (
  select relname, (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I', relname), false, true, '')))[1]::text as n
  from pg_class c join pg_namespace s on s.oid = c.relnamespace
  where s.nspname = 'public' and c.relkind = 'r' and relname <> 'flyway_schema_history') t"

# server_az source|target: "subscription-id|resource-group|server" of the server in Azure.
server_az() {
  local entry prefix group server sid
  case "$1" in source) entry="$SRC_SERVER_AZ" ;; target) entry="$TGT_SERVER_AZ" ;; *) die "server_az: source or target" ;; esac
  IFS='|' read -r prefix group server <<<"$entry"
  sid="$(az account list --query "[?starts_with(id, '$prefix')].id | [0]" -o tsv)"
  printf '%s|%s|%s' "$sid" "$group" "$server"
}

# server_storage_free source|target: the free storage of the server in bytes (Azure metric storage_free, the newest minute of the last
# 15 minutes), empty if the metric has no value. B1 of the thesis compares the WAL held back with the free storage at the start.
server_storage_free() {
  local sid group server id
  IFS='|' read -r sid group server <<<"$(server_az "$1")"
  id="$(az postgres flexible-server show --subscription "$sid" -g "$group" -n "$server" --query id -o tsv)" || return 0
  az monitor metrics list --resource "$id" --metric storage_free --interval PT1M --aggregation Maximum --offset 15m \
    --query 'value[0].timeseries[0].data[?maximum != null].maximum | [-1]' -o tsv 2>/dev/null | awk 'NF { printf "%.0f", $1 }'
}

# ---------------------------------------------------------------------------------------------
# The services
# ---------------------------------------------------------------------------------------------

# api METHOD URL [JSON]: print the body; on an HTTP error print the answer of the service and fail.
api() {
  local method="$1" url="$2" body="${3:-}" out code
  out="$(mktemp)"
  if [ -n "$body" ]; then
    code="$(curl -sS --max-time 60 -o "$out" -w '%{http_code}' -X "$method" -H 'Content-Type: application/json' -d "$body" "$url")" || code=000
  else
    code="$(curl -sS --max-time 60 -o "$out" -w '%{http_code}' -X "$method" "$url")" || code=000
  fi
  if [ "${code#2}" = "$code" ]; then
    log "HTTP $code from $method $url: $(head -c 400 "$out")"
    rm -f "$out"
    return 1
  fi
  cat "$out"
  rm -f "$out"
}

# event RUN_ID NAME [DETAILS]: put a phase of the run into events.csv of the load run.
event() {
  local run="$1" name="$2" details="${3:-}"
  [ -n "$run" ] || return 0
  api POST "$ADMIN_URL/load-runs/$run/events" \
    "$(jq -nc --arg e "$name" --arg d "$details" 'if $d == "" then {event:$e} else {event:$e,details:$d} end')" >/dev/null
  log "event $name${details:+ ($details)}"
}

# note NAME [DETAILS]: something the run wants to record that the administration service has no event for (its list of event names is
# fixed by the API contract: an unknown one is a 400 and ends the run). It goes to zusatz.csv in the directory of the run, which
# lib/run-summary.py reads.
note() {
  local name="$1" details="${2:-}"
  log "note $name${details:+ ($details)}"
  [ -n "${RUN_OUT:-}" ] || return 0
  [ -s "$RUN_OUT/zusatz.csv" ] || echo 'zeit_utc,ereignis,details' >"$RUN_OUT/zusatz.csv"
  printf '%s,%s,"%s"\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$name" "${details//\"/}" >>"$RUN_OUT/zusatz.csv"
}

# write_freeze URL true|false [RETRY_AFTER_SECONDS]
write_freeze() {
  api PUT "$1/ops/write-freeze" \
    "$(jq -nc --argjson e "$2" --argjson r "${3:-5}" '{enabled:$e,retryAfterSeconds:$r}')" >/dev/null
  log "write freeze of $1: $2"
}

# ---------------------------------------------------------------------------------------------
# The router (nginx in PROTO SOURCE): which environment answers.
# ---------------------------------------------------------------------------------------------

router_active() {
  # shellcheck disable=SC2016 # the $ is for sed, not for the shell
  kubectl --context "$SRC_CONTEXT" -n migration-router exec deploy/migration-router -- cat /tmp/active.conf \
    | sed -n 's/.*set \$active \([a-z]*\);.*/\1/p'
}

# router_switch source|target
router_switch() {
  case "$1" in source | target) ;; *) die "router_switch: source or target" ;; esac
  kubectl --context "$SRC_CONTEXT" -n migration-router exec deploy/migration-router -- \
    sh -c "cp /config/active-$1.conf /tmp/active.conf && nginx -s reload" >/dev/null 2>&1
  log "router now: $(router_active)"
}

# ---------------------------------------------------------------------------------------------
# Waiting for a result of the administration service
# ---------------------------------------------------------------------------------------------

# wait_status URL JQ_FIELD DONE_REGEX [TIMEOUT_SECONDS]: poll until the field matches.
wait_status() {
  local url="$1" field="$2" done_re="$3" timeout="${4:-3600}" start status
  start="$(now_s)"
  while :; do
    status="$(api GET "$url" | jq -r "$field")"
    if printf '%s' "$status" | grep -Eq "$done_re"; then
      printf '%s' "$status"
      return 0
    fi
    [ $(($(now_s) - start)) -lt "$timeout" ] || die "timeout waiting for $url (last: $status)"
    sleep 5
  done
}
