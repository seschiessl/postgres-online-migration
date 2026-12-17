package de.seschiessl.migrationconsumer.apply;

import java.util.concurrent.ExecutionException;

/** The Kafka broker of the tests for tests in other packages. */
public final class KafkaClusterAccess implements AutoCloseable {

    private final KafkaCluster cluster = new KafkaCluster();

    public static String bootstrapServers() {
        return KafkaCluster.KAFKA.getBootstrapServers();
    }

    public static KafkaClusterAccess open() {
        return new KafkaClusterAccess();
    }

    public void createTopic(String name, int partitions) throws ExecutionException, InterruptedException {
        cluster.createTopic(name, partitions);
    }

    public void send(String topic, String key, String value) throws ExecutionException, InterruptedException {
        cluster.send(topic, key, value);
    }

    public void transaction(String prefix, long txId, String... eventsByTable) throws ExecutionException, InterruptedException {
        cluster.transaction(prefix, txId, eventsByTable);
    }

    @Override
    public void close() {
        cluster.close();
    }
}
