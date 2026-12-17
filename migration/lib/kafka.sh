#!/usr/bin/env bash
# Kafka Connect in the TARGET cluster and the Kafka cluster in Confluent Cloud, for iterations 2 and 3.
# Source it after lib/common.sh, do not run it. Works with bash 3.2.

: "${CONNECT_NAMESPACE:=kafka-connect}"
: "${TGT_KEY_VAULT:=kv-prototarget-00000006}"
: "${TGT_SUBSCRIPTION_PREFIX:=00000006}"
# The role of the identity of Kafka Connect in the target database (tf-az-proto-target, kafka-connect-identity.tf).
: "${CONNECT_PG_USER:=id-connect-proto-target-gerwestce-001}"

# ---------------------------------------------------------------------------------------------------------------
# Kafka Connect: its REST interface is not exposed, it is reached through the pod.
# ---------------------------------------------------------------------------------------------------------------

# connect_api METHOD PATH [JSON]: print the answer, fail on an HTTP error.
connect_api() {
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    printf '%s' "$body" | kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" exec -i deploy/kafka-connect -c connect -- \
      curl -fsS --max-time 60 -X "$method" -H 'Content-Type: application/json' -d @- "http://localhost:8083$path"
  else
    kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" exec deploy/kafka-connect -c connect -- \
      curl -fsS --max-time 60 -X "$method" "http://localhost:8083$path"
  fi
}

# connect_scale N: start (1) or stop (0) the worker and wait until it answers.
connect_scale() {
  local n="$1"
  kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" scale deploy/kafka-connect --replicas="$n" >/dev/null
  if [ "$n" = "0" ]; then
    log "Kafka Connect stopped"
    return 0
  fi
  kubectl --context "$TGT_CONTEXT" -n "$CONNECT_NAMESPACE" rollout status deploy/kafka-connect --timeout=300s >/dev/null \
    || die "Kafka Connect did not start (kubectl -n $CONNECT_NAMESPACE describe pod, logs)"
  for _ in $(seq 1 60); do
    connect_api GET / >/dev/null 2>&1 && { log "Kafka Connect is up"; return 0; }
    sleep 3
  done
  die "Kafka Connect does not answer"
}

# connector_wait_running NAME: until the connector and its task run; a failed task is the end.
connector_wait_running() {
  local name="$1" state
  for _ in $(seq 1 60); do
    state="$(connect_api GET "/connectors/$name/status" 2>/dev/null | jq -r '[.connector.state, (.tasks[0].state // "none")] | join(" ")')" || state=""
    case "$state" in
      "RUNNING RUNNING") return 0 ;;
      *FAILED*)
        connect_api GET "/connectors/$name/status" | jq -r '.tasks[0].trace // .connector.trace' | head -12 >&2
        die "connector $name failed"
        ;;
    esac
    sleep 3
  done
  die "connector $name is not running after 3 minutes (last state: $state)"
}

# connect_delete_orphans: every connector that is still in Kafka Connect belongs to an earlier run that could not clean up (this
# worker is only used by these scripts, one run at a time). A leftover connector costs memory and, if its task failed, hides in the
# status. Call it after the worker is up.
connect_delete_orphans() {
  local c
  for c in $(connect_api GET /connectors | jq -r '.[]'); do
    log "removing the connector $c of an earlier run"
    connect_api DELETE "/connectors/$c" >/dev/null 2>&1 || true
  done
}

# connector_check NAME: end the run when the connector or one of its tasks has failed. A failed task does not start
# again by itself (Debezium and the sink retry the errors that can pass inside the task, so FAILED is the end), a
# connector that is only unreachable for a moment (the REST API of Kafka Connect does not answer) is not.
connector_check() {
  local name="$1" status
  status="$(connect_api GET "/connectors/$name/status" 2>/dev/null)" || return 0
  case "$(jq -r '[.connector.state, (.tasks[]?.state)] | join(" ")' <<<"$status")" in
    *FAILED*)
      jq -r '[.tasks[]? | select(.state == "FAILED") | .trace][0] // .connector.trace' <<<"$status" | head -12 >&2
      die "connector $name has failed"
      ;;
  esac
}

# ---------------------------------------------------------------------------------------------------------------
# Confluent Cloud: the REST API of the Kafka cluster, with the key of the administrator (sa-migration, tf-confluent).
# ---------------------------------------------------------------------------------------------------------------

_kv_secret() {
  az keyvault secret show --subscription "$(az account list --query "[?starts_with(id, '$TGT_SUBSCRIPTION_PREFIX')].id | [0]" -o tsv)" \
    --vault-name "$TGT_KEY_VAULT" --name "$1" --query value -o tsv
}

# The ID of the cluster is in the URL of every call and cannot be listed on Confluent Cloud (GET /kafka/v3/clusters is
# a 404 there). It is not a secret; tf-confluent creates the cluster (output kafka_cluster_id).
: "${KAFKA_CLUSTER_ID:=lkc-000000}"
KAFKA_REST=""
KAFKA_BOOTSTRAP=""
KAFKA_API_KEY=""
KAFKA_API_SECRET=""
# The lag of a consumer group is read with the Kafka protocol (lib/kafka-lag.py), in a virtualenv that is created on first use.
: "${KAFKA_VENV:=$HOME/.cache/tool-migration-venv}"
_KAFKA_LIB_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# kafka_init: the REST endpoint (from the bootstrap servers) and the credentials, read once. Call it in the main shell
# before the loops: the values are lost in a command substitution, and a call that asks the Key Vault twice per request
# would add seconds to every poll (also to the ones inside the write freeze).
kafka_init() {
  [ -z "$KAFKA_REST" ] || return 0
  local bootstrap
  bootstrap="$(_kv_secret confluent-kafka-bootstrap-servers)"
  KAFKA_API_KEY="$(_kv_secret confluent-kafka-api-key)"
  KAFKA_API_SECRET="$(_kv_secret confluent-kafka-api-secret)"
  KAFKA_REST="https://${bootstrap%%:*}:443"
  KAFKA_BOOTSTRAP="$bootstrap"
  if [ ! -x "$KAFKA_VENV/bin/python" ] || ! "$KAFKA_VENV/bin/python" -c 'import confluent_kafka' 2>/dev/null; then
    log "creating the Python environment for the Kafka lag ($KAFKA_VENV)"
    if ! python3 -m venv "$KAFKA_VENV" || ! "$KAFKA_VENV/bin/pip" install -q confluent-kafka; then
      die "could not install confluent-kafka into $KAFKA_VENV"
    fi
  fi
  kafka_rest GET "/kafka/v3/clusters/$KAFKA_CLUSTER_ID" >/dev/null 2>&1 || die "the Kafka cluster $KAFKA_CLUSTER_ID does not answer at $KAFKA_REST"
}

# kafka_rest METHOD PATH: the credentials go through stdin (curl -K -), not through the argument list.
kafka_rest() {
  printf 'user = "%s:%s"\n' "$KAFKA_API_KEY" "$KAFKA_API_SECRET" | curl -fsS --max-time 60 -K - -X "$1" "$KAFKA_REST$2"
}

# group_lag GROUP [TOPIC_PREFIX]: the records that the group has not committed yet (-1 while it has committed nothing). Needs kafka_init in
# the main shell first. The sink commits every offset.flush.interval.ms (10 s), so a lag of 0 is known up to that long after the sink
# has applied the last record.
group_lag() {
  KAFKA_BOOTSTRAP="$KAFKA_BOOTSTRAP" KAFKA_API_KEY="$KAFKA_API_KEY" KAFKA_API_SECRET="$KAFKA_API_SECRET" \
    "$KAFKA_VENV/bin/python" "$_KAFKA_LIB_DIR/kafka-lag.py" "$1" "${2:-}" 2>/dev/null || echo -1
}

# delete_topics_with_prefix PREFIX: the topics of a run (and the heartbeat topic of its source connector).
delete_topics_with_prefix() {
  local prefix="$1" topic
  kafka_rest GET "/kafka/v3/clusters/$KAFKA_CLUSTER_ID/topics" | jq -r --arg p "$prefix" '.data[].topic_name | select(startswith($p) or startswith("__debezium-heartbeat." + $p))' \
    | while read -r topic; do
        kafka_rest DELETE "/kafka/v3/clusters/$KAFKA_CLUSTER_ID/topics/$topic" >/dev/null 2>&1 && log "topic $topic deleted"
      done
}

# delete_orphan_topics: the topics of earlier runs that could not clean up (i2-*, i3-* and the heartbeat topics of their connectors).
delete_orphan_topics() {
  local topic
  kafka_rest GET "/kafka/v3/clusters/$KAFKA_CLUSTER_ID/topics" | jq -r '.data[].topic_name | select(test("^(__debezium-heartbeat\\.)?i[23]-"))' \
    | while read -r topic; do
        kafka_rest DELETE "/kafka/v3/clusters/$KAFKA_CLUSTER_ID/topics/$topic" >/dev/null 2>&1 && log "orphan topic $topic deleted"
      done
}
