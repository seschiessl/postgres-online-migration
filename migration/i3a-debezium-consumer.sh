#!/usr/bin/env bash
# Iteration 3a: Debezium, Kafka and the own consumer, with a write freeze for the cutover. See i3-debezium-consumer.sh.
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec env VARIANT=i3a "$here/i3-debezium-consumer.sh" "$@"
