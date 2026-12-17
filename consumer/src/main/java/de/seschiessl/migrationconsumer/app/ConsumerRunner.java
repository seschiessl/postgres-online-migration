package de.seschiessl.migrationconsumer.app;

import de.seschiessl.migrationconsumer.apply.Mode;
import de.seschiessl.migrationconsumer.apply.RowWriter;
import de.seschiessl.migrationconsumer.apply.SnapshotLoader;
import de.seschiessl.migrationconsumer.apply.StatementBuilder;
import de.seschiessl.migrationconsumer.apply.StreamReader;
import de.seschiessl.migrationconsumer.apply.TransactionApplier;
import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * The life of the consumer: the snapshot in the order of the foreign keys, then the stream. It runs in a thread of its own so that the
 * status stays readable; an error ends the loop, is kept in the status ({@code phase = FAILED}) and is not retried: the run is repeated
 * from scratch (section 7 of docs/i3-design.md).
 */
@Component
public class ConsumerRunner implements ApplicationRunner, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ConsumerRunner.class);

    private final ConsumerProperties properties;
    private final DataSource dataSource;
    private final ConsumerStatus status;
    private volatile boolean running = true;
    private Thread thread;

    public ConsumerRunner(ConsumerProperties properties, DataSource dataSource, ConsumerStatus status) {
        this.properties = properties;
        this.dataSource = dataSource;
        this.status = status;
    }

    @Override
    public void run(ApplicationArguments args) {
        thread = Thread.ofPlatform().name("consumer").start(this::loop);
    }

    private void loop() {
        try {
            Catalog catalog = Catalog.load(dataSource, properties.schemas(), properties.excludedTables());
            if (!catalog.unsupportedColumns().isEmpty()) {
                throw new IllegalStateException("Columns whose type the consumer cannot read from Debezium's JSON: " + catalog.unsupportedColumns());
            }
            PositionStore positions = new PositionStore(properties.run());
            StatementBuilder statements = new StatementBuilder();

            status.phase(ConsumerStatus.Phase.SNAPSHOT);
            try (KafkaConsumer<String, String> kafka = newKafkaConsumer()) {
                SnapshotLoader loader = new SnapshotLoader(kafka, properties.topicPrefix(), catalog, dataSource, new RowWriter(catalog, statements),
                        positions, properties.snapshotBatch(), properties.discoveryMillis());
                while (running && !loader.poll(Duration.ofMillis(500))) {
                    status.snapshot(loader.rowsApplied(), loader.rowsExpected());
                }
                status.snapshot(loader.rowsApplied(), loader.rowsExpected());
            }
            if (!running) {
                return;
            }

            status.phase(ConsumerStatus.Phase.STREAM);
            TransactionApplier applier = new TransactionApplier(dataSource, catalog, statements, positions, properties.maxAttempts(), properties.pauseMillis());
            try (KafkaConsumer<String, String> kafka = newKafkaConsumer()) {
                StreamReader reader = new StreamReader(kafka, properties.topicPrefix(), catalog, dataSource, applier, positions, Mode.TOLERANT,
                        (tx, result, markers, mode) -> {
                            status.transactionApplied(result.applied(), result.skippedConflicts() + result.skippedMissing(), result.skippedTargetWrites(), result.alreadyApplied(), mode);
                            for (StreamReader.MarkerEvent m : markers) {
                                Long lag = null;
                                try {
                                    if (m.createdAt() != null) {
                                        lag = Math.max(0, System.currentTimeMillis() - Instant.parse(m.createdAt()).toEpochMilli());
                                    }
                                } catch (RuntimeException ignored) {
                                    // a marker without a readable time has no lag
                                }
                                status.marker(m.name(), lag);
                            }
                        }, properties.discoveryMillis());
                while (running) {
                    if (status.targetLeadsRequested()) {
                        reader.requestMode(Mode.TARGET_LEADS);
                    }
                    reader.poll(Duration.ofMillis(200));
                    status.stream(reader.mode().name(), reader.pendingTransactions(), reader.oldestPendingCommitMs());
                }
            }
        } catch (Exception e) {
            log.error("The consumer stops: {}", e.getMessage(), e);
            status.failed(e);
        }
    }

    private KafkaConsumer<String, String> newKafkaConsumer() {
        Properties p = new Properties();
        p.putAll(properties.kafka());
        p.put("key.deserializer", StringDeserializer.class.getName());
        p.put("value.deserializer", StringDeserializer.class.getName());
        p.put("enable.auto.commit", "false"); // the position is in the target, in the same transaction as the changes
        return new KafkaConsumer<>(p);
    }

    @Override
    public void close() throws InterruptedException {
        running = false;
        if (thread != null) {
            thread.join(10_000);
        }
    }
}
