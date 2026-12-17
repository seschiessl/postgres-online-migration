package de.seschiessl.migrationconsumer.apply;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.Position;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the stream of Debezium and applies it transaction by transaction (sections 1 and 3 of docs/i3-design.md).
 *
 * <p>It assigns the partitions itself (no consumer group, no rebalancing) and starts from the stored position: after a restart nothing is
 * applied twice and nothing is left out. The topics of the tables are created by Debezium when their first event arrives, so the
 * reader looks for new ones every few seconds. Events of the snapshot are not its business here ({@code snapshot = true} is skipped).
 *
 * <p>{@link #poll} does one round of reading and applying, so that a test (or the loop of the application) controls the pace.
 */
public final class StreamReader {

    /** What happened to a transaction: for the status, the counters and the markers. */
    public interface Listener {
        void applied(SourceTransaction transaction, ApplyResult result, List<MarkerEvent> markers, Mode mode);
    }

    /** A row of {@code migration.marker} that the source has written: the start and end marker, or the heartbeat. */
    public record MarkerEvent(Long id, String name, String createdAt, long committedAtMs) {
    }

    private record PendingEnd(TransactionMarker marker, long offset) {
    }

    private static final Logger log = LoggerFactory.getLogger(StreamReader.class);
    private static final String MARKER_TABLE = "migration.marker";
    /** The transaction with this marker is the first after which the target is a committed state of the source: from there on strict. */
    public static final String START_MARKER = "start";

    private final Consumer<String, String> kafka;
    private final String prefix;
    private final Catalog catalog;
    private final DataSource dataSource;
    private final TransactionApplier applier;
    private final PositionStore positions;
    private final EventParser parser = new EventParser();
    private final TransactionAssembler assembler = new TransactionAssembler();
    private final Deque<PendingEnd> pending = new ArrayDeque<>();
    private final Set<TopicPartition> assigned = new HashSet<>();
    private final Listener listener;
    private final long discoveryMillis;

    private Position stored = Position.NONE;
    private volatile Mode mode;
    private final AtomicReference<Mode> requestedMode = new AtomicReference<>();
    private long lastDiscovery;
    private boolean started;

    public StreamReader(Consumer<String, String> kafka, String prefix, Catalog catalog, DataSource dataSource, TransactionApplier applier,
                        PositionStore positions, Mode initialMode, Listener listener, long discoveryMillis) {
        this.kafka = kafka;
        this.prefix = prefix;
        this.catalog = catalog;
        this.dataSource = dataSource;
        this.applier = applier;
        this.positions = positions;
        this.mode = initialMode;
        this.listener = listener;
        this.discoveryMillis = discoveryMillis;
    }

    public Mode mode() {
        return mode;
    }

    /** Transactions whose END has been read but which are not applied yet (consumer_lag_tx of the design). */
    public int pendingTransactions() {
        return pending.size();
    }

    /** The commit time on the source of the oldest transaction that is not applied yet, 0 if there is none (for consumer_lag_ms). */
    public long oldestPendingCommitMs() {
        PendingEnd head = pending.peek();
        return head == null ? 0 : head.marker().tsMs();
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    /**
     * Ask for another mode from another thread (the application of the status): it takes effect at the next boundary between two
     * transactions, never in the middle of one.
     */
    public void requestMode(Mode mode) {
        requestedMode.set(mode);
    }

    /** One round: look for new topics, read, apply every transaction that is complete. Returns the number of transactions applied. */
    public int poll(Duration timeout) throws SQLException {
        if (!started) {
            try (Connection c = dataSource.getConnection()) {
                stored = positions.load(c);
            }
            started = true;
        }
        long now = System.currentTimeMillis();
        if (now - lastDiscovery >= discoveryMillis) {
            discoverTopics();
            lastDiscovery = now;
        }
        if (assigned.isEmpty()) {
            sleep(timeout);
            return 0;
        }
        for (ConsumerRecord<String, String> record : kafka.poll(timeout)) {
            read(record);
        }
        return applyComplete();
    }

    private void read(ConsumerRecord<String, String> record) {
        if (record.topic().equals(transactionTopic())) {
            TransactionMarker marker = parser.parseTransaction(record.value());
            if (marker.kind() == TransactionMarker.Kind.END) {
                pending.add(new PendingEnd(marker, record.offset()));
            }
            return;
        }
        ChangeEvent event = parser.parseChange(record.value());
        if (event == null || event.snapshot() || event.op() == Op.READ) {
            return;
        }
        assembler.add(record.topic() + "-" + record.partition(), record.offset(), event);
    }

    private int applyComplete() throws SQLException {
        int count = 0;
        takeRequestedMode();
        while (!pending.isEmpty()) {
            PendingEnd end = pending.peek();
            if (isApplied(end.marker().txId())) {
                // Debezium sent a transaction again that is applied already: its events are of no use
                assembler.discard(end.marker().txId());
                pending.poll();
                continue;
            }
            SourceTransaction complete = assembler.tryAssemble(end.marker());
            if (complete == null) {
                break;
            }
            pending.poll();
            List<MarkerEvent> markers = new ArrayList<>();
            List<ChangeEvent> data = new ArrayList<>();
            for (ChangeEvent e : complete.events()) {
                if (e.tableId().equals(MARKER_TABLE)) {
                    if (e.op() == Op.CREATE && e.after().containsKey("name")) {
                        markers.add(new MarkerEvent(e.after().containsKey("id") ? e.after().get("id").asLong() : null, e.after().get("name").asString(),
                                e.after().containsKey("created_at") ? e.after().get("created_at").asString() : null, end.marker().tsMs()));
                    }
                } else {
                    data.add(e);
                }
            }
            SourceTransaction toApply = new SourceTransaction(complete.txId(), data);
            Position position = new Position(end.offset(), assembler.nextOffsets(currentPositions()));
            Mode usedMode = mode;
            ApplyResult result = applier.apply(toApply, usedMode, position, markers);
            count++;
            // Between two transactions, not after a round of reading: one round can apply several.
            if (mode == Mode.TOLERANT && markers.stream().anyMatch(m -> m.name().equals(START_MARKER))) {
                mode = Mode.STRICT;
            }
            takeRequestedMode();
            listener.applied(toApply, result, markers, usedMode);
        }
        return count;
    }

    private void takeRequestedMode() {
        Mode requested = requestedMode.getAndSet(null);
        if (requested != null) {
            mode = requested;
        }
    }

    private boolean isApplied(long txId) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return positions.isApplied(c, txId);
        }
    }

    private Map<String, Long> currentPositions() {
        Map<String, Long> result = new HashMap<>();
        for (TopicPartition tp : assigned) {
            if (!tp.topic().equals(transactionTopic())) {
                result.put(tp.topic() + "-" + tp.partition(), kafka.position(tp));
            }
        }
        return result;
    }

    private String transactionTopic() {
        return prefix + ".transaction";
    }

    /** Debezium creates the topic of a table with its first event: assign new partitions as they appear and go to the stored position. */
    private void discoverTopics() {
        Map<String, List<PartitionInfo>> topics = kafka.listTopics();
        List<TopicPartition> newPartitions = new ArrayList<>();
        for (Map.Entry<String, List<PartitionInfo>> e : topics.entrySet()) {
            if (!isOurs(e.getKey())) {
                continue;
            }
            for (PartitionInfo p : e.getValue()) {
                TopicPartition tp = new TopicPartition(p.topic(), p.partition());
                if (!assigned.contains(tp)) {
                    newPartitions.add(tp);
                }
            }
        }
        if (newPartitions.isEmpty()) {
            return;
        }
        assigned.addAll(newPartitions);
        kafka.assign(assigned);
        for (TopicPartition tp : newPartitions) {
            if (tp.topic().equals(transactionTopic())) {
                if (stored.transactionOffset() >= 0) {
                    kafka.seek(tp, stored.transactionOffset() + 1);
                } else {
                    kafka.seekToBeginning(List.of(tp));
                }
            } else {
                Long next = stored.nextOffsets().get(tp.topic() + "-" + tp.partition());
                if (next != null) {
                    kafka.seek(tp, next);
                } else {
                    kafka.seekToBeginning(List.of(tp));
                }
            }
            log.info("Reading {}", tp);
        }
    }

    private boolean isOurs(String topic) {
        if (topic.equals(transactionTopic())) {
            return true;
        }
        if (!topic.startsWith(prefix + ".")) {
            return false;
        }
        String table = topic.substring(prefix.length() + 1);
        if (table.equals(MARKER_TABLE)) {
            return true;
        }
        return catalog.tables().stream().anyMatch(t -> t.id().equals(table));
    }

    private static void sleep(Duration timeout) {
        try {
            Thread.sleep(timeout.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
