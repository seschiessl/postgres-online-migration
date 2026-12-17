#!/usr/bin/env python3
"""How far a consumer group is behind: the records that it has not committed yet, over all partitions of its topics.

Usage: kafka-lag.py GROUP [TOPIC_PREFIX]
       the connection comes from the environment: KAFKA_BOOTSTRAP, KAFKA_API_KEY, KAFKA_API_SECRET.

Prints the lag, or -1 while the group has committed nothing yet. With TOPIC_PREFIX every partition of the topics that start with it
counts, also those where the group has not committed yet (they count from the beginning of the log, like the sink starts), so a
partition that nobody has read does not make the group look finished.

The REST API of Confluent Cloud has no lag endpoint that works for a Kafka Connect sink (the lags answer 404, the consumers list is
empty), so this talks to the brokers with the Kafka protocol.
"""
import os
import sys
import uuid

from confluent_kafka import Consumer, ConsumerGroupTopicPartitions, TopicPartition
from confluent_kafka.admin import AdminClient


def main():
    group = sys.argv[1]
    prefix = sys.argv[2] if len(sys.argv) > 2 else ""
    conf = {
        "bootstrap.servers": os.environ["KAFKA_BOOTSTRAP"],
        "security.protocol": "SASL_SSL",
        "sasl.mechanisms": "PLAIN",
        "sasl.username": os.environ["KAFKA_API_KEY"],
        "sasl.password": os.environ["KAFKA_API_SECRET"],
    }
    admin = AdminClient(conf)
    committed = {}
    result = admin.list_consumer_group_offsets([ConsumerGroupTopicPartitions(group)])[group].result(timeout=30)
    for tp in result.topic_partitions:
        if tp.offset >= 0:
            committed[(tp.topic, tp.partition)] = tp.offset
    if not committed:
        print(-1)
        return

    consumer = Consumer({**conf, "group.id": "lag-probe-" + uuid.uuid4().hex[:8], "enable.auto.commit": False})
    try:
        partitions = set(committed)
        if prefix:
            for topic, meta in consumer.list_topics(timeout=30).topics.items():
                if topic.startswith(prefix):
                    partitions.update((topic, p) for p in meta.partitions)
        lag = 0
        for topic, partition in partitions:
            low, high = consumer.get_watermark_offsets(TopicPartition(topic, partition), timeout=30)
            lag += max(0, high - max(committed.get((topic, partition), low), low))
        print(lag)
    finally:
        consumer.close()


main()
