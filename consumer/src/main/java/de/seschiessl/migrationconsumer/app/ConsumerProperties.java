package de.seschiessl.migrationconsumer.app;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the consumer ({@code consumer.*}).
 *
 * @param run             name of the run: the key of the position in {@code migration.apply_state}, a new one for every run
 * @param topicPrefix     the {@code topic.prefix} of the Debezium connector of the run ({@code i3-<run>})
 * @param schemas         the schemas of the target whose tables are migrated
 * @param excludedTables  tables ({@code schema.name}) that are not migrated
 * @param snapshotBatch   rows per transaction of the target in the snapshot
 * @param maxAttempts     how often a transaction is tried again after an error that says "try again"
 * @param pauseMillis     pause before the next attempt, multiplied by the number of the attempt
 * @param discoveryMillis how often to look for topics that Debezium has created since
 * @param kafka           properties of the Kafka client (bootstrap.servers, security.protocol, sasl.*); no group.id: the partitions are assigned
 */
@ConfigurationProperties("consumer")
public record ConsumerProperties(String run, String topicPrefix, List<String> schemas, List<String> excludedTables, int snapshotBatch,
                                 int maxAttempts, long pauseMillis, long discoveryMillis, Map<String, String> kafka) {

    public ConsumerProperties {
        schemas = schemas == null || schemas.isEmpty() ? List.of("public") : schemas;
        excludedTables = excludedTables == null ? List.of("public.flyway_schema_history") : excludedTables;
        snapshotBatch = snapshotBatch <= 0 ? 500 : snapshotBatch;
        maxAttempts = maxAttempts <= 0 ? 10 : maxAttempts;
        pauseMillis = pauseMillis <= 0 ? 200 : pauseMillis;
        discoveryMillis = discoveryMillis <= 0 ? 5000 : discoveryMillis;
        kafka = kafka == null ? Map.of() : kafka;
    }
}
