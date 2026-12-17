package de.seschiessl.migrationconsumer.apply;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Collects the events of the table topics until a transaction is complete (section 3 of docs/i3-design.md).
 *
 * <p>The transaction topic has one partition, so its {@code END} events come in the order of the commits. The events of a
 * transaction are in the topics of their tables, spread over the partitions, and in every partition they come after those of all
 * earlier transactions. For an {@code END} the assembler takes the events with its transaction id until the counts per table match
 * the counts of the {@code END}. Events of later transactions stay in the buffer.
 *
 * <p>After a crash Debezium sends events again. An event that is in the buffer twice (same table, same {@code lsn}) counts once;
 * an event of a transaction that is applied already is dropped by {@link #discard} and never gets applied twice (the consumer also
 * checks {@code migration.applied_tx}).
 */
public final class TransactionAssembler {

    private record Buffered(String partition, long offset, ChangeEvent event) {
    }

    /** Events by transaction id, in the order in which they arrived. */
    private final Map<Long, List<Buffered>> byTx = new LinkedHashMap<>();
    /** The lowest offset still in the buffer, per partition. */
    private final Map<String, TreeMap<Long, Integer>> offsetsInBuffer = new HashMap<>();

    public void add(String partition, long offset, ChangeEvent event) {
        byTx.computeIfAbsent(event.txId(), k -> new ArrayList<>()).add(new Buffered(partition, offset, event));
        offsetsInBuffer.computeIfAbsent(partition, k -> new TreeMap<>()).merge(offset, 1, Integer::sum);
    }

    /**
     * The transaction of the {@code END}, if all its events are in the buffer, otherwise null (read more). The events leave the buffer.
     *
     * @throws IllegalStateException if there are more events than the {@code END} counts, also after the duplicates are removed
     */
    public SourceTransaction tryAssemble(TransactionMarker end) {
        List<Buffered> candidates = byTx.getOrDefault(end.txId(), List.of());
        // duplicates (Debezium sent the event again): the same table and the same position in the WAL
        Map<String, Buffered> unique = new LinkedHashMap<>();
        for (Buffered b : candidates) {
            unique.putIfAbsent(b.event().tableId() + "@" + b.event().lsn(), b);
        }
        Map<String, Integer> have = new HashMap<>();
        unique.values().forEach(b -> have.merge(b.event().tableId(), 1, Integer::sum));
        for (Map.Entry<String, Integer> expected : end.perTable().entrySet()) {
            int count = have.getOrDefault(expected.getKey(), 0);
            if (count < expected.getValue()) {
                return null;
            }
            if (count > expected.getValue()) {
                throw new IllegalStateException("Transaction " + end.txId() + " has " + count + " events for " + expected.getKey()
                        + " in Kafka but its END says " + expected.getValue() + ": the consumer does not guess which ones belong to it");
            }
        }
        Set<String> expectedTables = end.perTable().keySet();
        if (!expectedTables.containsAll(have.keySet())) {
            Set<String> extra = new HashSet<>(have.keySet());
            extra.removeAll(expectedTables);
            throw new IllegalStateException("Transaction " + end.txId() + " has events for " + extra + " in Kafka that its END does not count");
        }
        List<ChangeEvent> events = unique.values().stream().map(Buffered::event)
                .sorted(Comparator.comparingInt(ChangeEvent::totalOrder)).toList();
        discard(end.txId());
        return new SourceTransaction(end.txId(), events);
    }

    /** Drops everything that is buffered for a transaction (applied, or sent again after it was applied). */
    public void discard(long txId) {
        List<Buffered> removed = byTx.remove(txId);
        if (removed == null) {
            return;
        }
        for (Buffered b : removed) {
            TreeMap<Long, Integer> offsets = offsetsInBuffer.get(b.partition());
            offsets.merge(b.offset(), -1, Integer::sum);
            if (offsets.get(b.offset()) <= 0) {
                offsets.remove(b.offset());
            }
        }
    }

    public boolean hasEventsOf(long txId) {
        return byTx.containsKey(txId);
    }

    public int bufferedEvents() {
        return byTx.values().stream().mapToInt(List::size).sum();
    }

    /**
     * The offset to start reading from after a restart, per partition: the first event that is still in the buffer, or, if there is
     * none, the position of the consumer. Everything before it is applied or irrelevant.
     */
    public Map<String, Long> nextOffsets(Map<String, Long> consumerPositions) {
        Map<String, Long> result = new HashMap<>(consumerPositions);
        offsetsInBuffer.forEach((partition, offsets) -> {
            if (!offsets.isEmpty()) {
                result.merge(partition, offsets.firstKey(), Math::min);
            }
        });
        return result;
    }
}
