#!/usr/bin/env bash
# Iteration 3b: Debezium, Kafka and the own consumer, the cutover without a write freeze. See i3-debezium-consumer.sh.
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec env VARIANT=i3b "$here/i3-debezium-consumer.sh" "$@"
