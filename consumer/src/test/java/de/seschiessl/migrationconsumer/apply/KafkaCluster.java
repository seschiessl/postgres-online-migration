package de.seschiessl.migrationconsumer.apply;

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.testcontainers.kafka.KafkaContainer;

/** A real Kafka broker, and the helpers to write what Debezium writes (events of the tables and BEGIN/END of the transaction topic). */
final class KafkaCluster implements AutoCloseable {

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.0.0");

    static {
        KAFKA.start();
    }

    private final KafkaProducer<String, String> producer;

    KafkaCluster() {
        Properties p = new Properties();
        p.put("bootstrap.servers", KAFKA.getBootstrapServers());
        p.put("key.serializer", StringSerializer.class.getName());
        p.put("value.serializer", StringSerializer.class.getName());
        p.put("acks", "all");
        this.producer = new KafkaProducer<>(p);
    }

    static KafkaConsumer<String, String> newConsumer() {
        Properties p = new Properties();
        p.put("bootstrap.servers", KAFKA.getBootstrapServers());
        p.put("key.deserializer", StringDeserializer.class.getName());
        p.put("value.deserializer", StringDeserializer.class.getName());
        p.put("enable.auto.commit", "false");
        return new KafkaConsumer<>(p); // no group: the partitions are assigned by the reader
    }

    void createTopic(String name, int partitions) throws ExecutionException, InterruptedException {
        try (Admin admin = Admin.create(Map.<String, Object>of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(name, partitions, (short) 1))).all().get();
        }
    }

    /** What Debezium writes for one transaction: BEGIN, the events (each to the topic of its table), END with the counts. */
    void transaction(String prefix, long txId, String... eventsByTable) throws ExecutionException, InterruptedException {
        // eventsByTable: pairs "table", "json"
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        send(prefix + ".transaction", "{\"id\":\"" + txId + "\"}", "{\"status\":\"BEGIN\",\"id\":\"" + txId + ":1\",\"event_count\":null,\"data_collections\":null,\"ts_ms\":1795539035000}");
        for (int i = 0; i < eventsByTable.length; i += 2) {
            String table = eventsByTable[i];
            counts.merge(table.contains(".") ? table : "public." + table, 1, Integer::sum);
            send(prefix + "." + (table.contains(".") ? table : "public." + table), "{\"k\":" + i + "}", eventsByTable[i + 1]);
        }
        StringBuilder collections = new StringBuilder();
        counts.forEach((t, n) -> collections.append(collections.isEmpty() ? "" : ",").append("{\"data_collection\":\"").append(t).append("\",\"event_count\":").append(n).append("}"));
        send(prefix + ".transaction", "{\"id\":\"" + txId + "\"}", "{\"status\":\"END\",\"id\":\"" + txId + ":99\",\"event_count\":" + (eventsByTable.length / 2)
                + ",\"data_collections\":[" + collections + "],\"ts_ms\":1795539035500}");
    }

    org.apache.kafka.clients.producer.RecordMetadata send(String topic, String key, String value) throws ExecutionException, InterruptedException {
        return producer.send(new ProducerRecord<>(topic, key, value)).get();
    }

    /** Without waiting for the answer: for many records, call {@link #flush()} afterwards. */
    void sendAsync(String topic, String key, String value) {
        producer.send(new ProducerRecord<>(topic, key, value));
    }

    void flush() {
        producer.flush();
    }

    @Override
    public void close() {
        producer.close();
    }
}
