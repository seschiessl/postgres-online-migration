#!/usr/bin/env bash
# The own consumer of iteration 3 (service-migration-consumer) in the TARGET cluster. Source it after lib/common.sh, do not run it.
# Works with bash 3.2.

: "${CONSUMER_NAMESPACE:=migration-consumer}"
# The role of the identity of the consumer in the target database (tf-az-proto-target, migration-consumer-identity.tf).
: "${CONSUMER_PG_USER:=id-consumer-proto-target-gerwestce-001}"
# The status of the consumer is reached through kubectl port-forward (the image has no curl, the network policy lets nothing in).
: "${CONSUMER_LOCAL_PORT:=18081}"

CONSUMER_PF_PID=""

_consumer_kubectl() { kubectl --context "$TGT_CONTEXT" -n "$CONSUMER_NAMESPACE" "$@"; }

_consumer_forward() {
  [ -z "$CONSUMER_PF_PID" ] || kill "$CONSUMER_PF_PID" 2>/dev/null || true
  _consumer_kubectl port-forward deploy/migration-consumer "$CONSUMER_LOCAL_PORT:8080" >/dev/null 2>&1 &
  CONSUMER_PF_PID=$!
  for _ in $(seq 1 30); do
    curl -fsS --max-time 3 "http://127.0.0.1:$CONSUMER_LOCAL_PORT/actuator/health" >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}

# consumer_start RUN PREFIX: set the run and the topic prefix of the Debezium connector, start the pod, open the port-forward.
consumer_start() {
  local run="$1" prefix="$2"
  _consumer_kubectl set env deploy/migration-consumer "CONSUMER_RUN=$run" "CONSUMER_TOPIC_PREFIX=$prefix" >/dev/null
  _consumer_kubectl scale deploy/migration-consumer --replicas=1 >/dev/null
  _consumer_kubectl rollout status deploy/migration-consumer --timeout=300s >/dev/null \
    || die "the consumer did not start (kubectl -n $CONSUMER_NAMESPACE describe pod, logs)"
  _consumer_forward || die "the consumer does not answer on its port (kubectl -n $CONSUMER_NAMESPACE logs deploy/migration-consumer)"
  log "the consumer runs (run $run, topics $prefix.*)"
}

# consumer_stop: close the port-forward, stop the pod.
consumer_stop() {
  [ -z "$CONSUMER_PF_PID" ] || kill "$CONSUMER_PF_PID" 2>/dev/null || true
  CONSUMER_PF_PID=""
  _consumer_kubectl scale deploy/migration-consumer --replicas=0 >/dev/null 2>&1 || true
  log "the consumer stopped"
}

# consumer_status: the JSON of GET /status. One more try with a new port-forward if the old one is gone (the pod restarted).
consumer_status() {
  curl -fsS --max-time 10 "http://127.0.0.1:$CONSUMER_LOCAL_PORT/status" 2>/dev/null && return 0
  _consumer_forward || return 1
  curl -fsS --max-time 10 "http://127.0.0.1:$CONSUMER_LOCAL_PORT/status"
}

# consumer_field JQ_EXPRESSION: one value of the status, empty if the status is not available.
consumer_field() {
  consumer_status 2>/dev/null | jq -r "$1" 2>/dev/null || true
}

# consumer_check_not_failed: end the run when the consumer has stopped with an error.
consumer_check_not_failed() {
  local phase
  phase="$(consumer_field '.phase')"
  if [ "$phase" = "FAILED" ]; then
    log "the consumer says: $(consumer_field '.error')"
    die "the consumer has failed (kubectl -n $CONSUMER_NAMESPACE logs deploy/migration-consumer)"
  fi
}

# consumer_marker_applied NAME: whether the consumer has applied the marker NAME (true or false).
consumer_marker_applied() {
  consumer_field "[.markers[].name] | index(\"$1\") != null"
}

# consumer_target_leads: tell the consumer that the target leads from now on (cutover without a write freeze). The consumer
# switches at the next boundary between two transactions; wait for it with consumer_mode_is TARGET_LEADS.
consumer_target_leads() {
  curl -fsS --max-time 10 -X POST "http://127.0.0.1:$CONSUMER_LOCAL_PORT/target-leads" >/dev/null 2>&1 && return 0
  _consumer_forward || return 1
  curl -fsS --max-time 10 -X POST "http://127.0.0.1:$CONSUMER_LOCAL_PORT/target-leads" >/dev/null
}

# consumer_mode_is MODE: whether the consumer applies in this mode (true or false).
consumer_mode_is() {
  [ "$(consumer_field '.mode')" = "$1" ] && echo true || echo false
}
