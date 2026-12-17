package de.seschiessl.migrationconsumer.apply;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.catalog.Catalog.SelfReference;
import de.seschiessl.migrationconsumer.catalog.TableInfo;
import de.seschiessl.migrationconsumer.position.Position;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Savepoint;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads the snapshot of Debezium into the target in the order of the foreign keys, with the checks on (section 2 of docs/i3-design.md).
 *
 * <ul>
 *   <li><b>Order:</b> a table is read when all tables that it references are complete; the partitions of the others are paused, their events
 *       wait in Kafka, whatever order Debezium read the tables in (alphabetical: {@code attachment} before {@code message}).</li>
 *   <li><b>Complete:</b> when as many rows are applied as {@code TABLE_SCAN_COMPLETED} reports for the table ({@code total_rows_scanned}).
 *       A table that is empty has no topic and a count of 0.</li>
 *   <li><b>Self references</b> ({@code folder.parent_id}, {@code message.in_reply_to}): the rows of a table are spread over the partitions, so
 *       a child can come before its parent. Such a row waits in a list that is tried again after every batch.</li>
 *   <li><b>Where the snapshot ends:</b> in a partition the events of the stream follow those of the snapshot. At the first event that is not
 *       from the snapshot the loader goes back to it and stops reading the partition; the stream reader continues there.</li>
 *   <li><b>Restart:</b> the rows applied per table and the next offset of every partition are stored in the same transaction as the rows. A
 *       row that waits for its parent is not counted as read, so a restart reads it again.</li>
 * </ul>
 */
public final class SnapshotLoader {

    private record Row(TopicPartition partition, long offset, ChangeEvent event) {
    }

    private static final Logger log = LoggerFactory.getLogger(SnapshotLoader.class);

    private final Consumer<String, String> kafka;
    private final String prefix;
    private final Catalog catalog;
    private final DataSource dataSource;
    private final RowWriter writer;
    private final PositionStore positions;
    private final int batchSize;
    private final long discoveryMillis;
    private final EventParser parser = new EventParser();
    private final ObjectMapper mapper = JsonMapper.builder().build();

    private final Map<String, Long> expected = new HashMap<>();
    private final Map<String, Long> applied = new HashMap<>();
    private final Set<String> complete = new HashSet<>();
    private final Map<String, List<Row>> buffered = new LinkedHashMap<>();
    private final Map<String, List<Row>> waiting = new HashMap<>();
    private final Set<TopicPartition> assigned = new HashSet<>();
    private final Set<TopicPartition> reachedStream = new HashSet<>();
    private final Map<String, Long> nextOffsets = new HashMap<>();
    /** The keys that are on the target, per table with a self reference (as text): a row is written when the row that it refers to is in this set. */
    private final Map<String, Set<String>> loadedKeys = new HashMap<>();
    private long transactionOffset = -1;
    private boolean started;
    private long lastDiscovery;

    public SnapshotLoader(Consumer<String, String> kafka, String prefix, Catalog catalog, DataSource dataSource, RowWriter writer,
                          PositionStore positions, int batchSize, long discoveryMillis) {
        this.kafka = kafka;
        this.prefix = prefix;
        this.catalog = catalog;
        this.dataSource = dataSource;
        this.writer = writer;
        this.positions = positions;
        this.batchSize = batchSize;
        this.discoveryMillis = discoveryMillis;
    }

    /** One round of reading and applying. Returns true when every table is complete. */
    public boolean poll(Duration timeout) throws SQLException {
        if (!started) {
            start();
        }
        if (allComplete()) {
            return true;
        }
        long now = System.currentTimeMillis();
        if (now - lastDiscovery >= discoveryMillis) {
            discover();
            lastDiscovery = now;
        }
        completeFinishedTables(); // an empty table has no topic, and a notification may arrive before the rows
        updatePauses();
        if (assigned.isEmpty()) {
            sleep(timeout);
            return allComplete();
        }
        for (ConsumerRecord<String, String> record : kafka.poll(timeout)) {
            read(record);
        }
        for (String table : new ArrayList<>(buffered.keySet())) {
            flush(table);
        }
        completeFinishedTables();
        return allComplete();
    }

    public Map<String, Long> rowsApplied() {
        return Map.copyOf(applied);
    }

    public Map<String, Long> rowsExpected() {
        return Map.copyOf(expected);
    }

    public Set<String> completeTables() {
        return Set.copyOf(complete);
    }

    private void start() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            Position stored = positions.load(c);
            transactionOffset = stored.transactionOffset();
            nextOffsets.putAll(stored.nextOffsets());
            positions.loadSnapshot(c).forEach((table, row) -> {
                applied.put(table, row.rowsApplied());
                if (row.rowsExpected() != null) {
                    expected.put(table, row.rowsExpected());
                }
                if (row.complete()) {
                    complete.add(table);
                }
            });
        }
        // after a restart in the middle of a table with a self reference: the keys that are on the target already
        for (String table : catalog.loadOrder()) {
            if (!catalog.selfReferences(table).isEmpty() && !complete.contains(table) && applied.getOrDefault(table, 0L) > 0) {
                loadKeys(table);
            }
        }
        started = true;
    }

    private void loadKeys(String table) throws SQLException {
        TableInfo info = catalog.table(table.substring(0, table.indexOf('.')), table.substring(table.indexOf('.') + 1));
        String keyColumn = info.keyColumns().get(0);
        Set<String> keys = loadedKeys.computeIfAbsent(table, k -> new HashSet<>());
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("select cast(" + TableInfo.quote(keyColumn) + " as text) from " + info.qualifiedName())) {
            while (rs.next()) {
                keys.add(rs.getString(1));
            }
        }
        log.info("{} keys of {} are on the target already", keys.size(), table);
    }

    private boolean allComplete() {
        return complete.containsAll(catalog.loadOrder());
    }

    private boolean ready(String table) {
        return complete.containsAll(catalog.parentsOf(table));
    }

    private void read(ConsumerRecord<String, String> record) {
        if (record.topic().equals(prefix + ".notifications")) {
            JsonNode n = mapper.readTree(record.value());
            if ("TABLE_SCAN_COMPLETED".equals(n.path("type").asString()) && "Initial Snapshot".equals(n.path("aggregate_type").asString())) {
                JsonNode data = n.path("additional_data");
                expected.put(data.path("scanned_collection").asString(), Long.parseLong(data.path("total_rows_scanned").asString()));
            }
            return;
        }
        TopicPartition tp = new TopicPartition(record.topic(), record.partition());
        if (reachedStream.contains(tp)) {
            return; // after the first event of the stream; the records of this poll that follow it are read again later
        }
        ChangeEvent event = parser.parseChange(record.value());
        if (event == null) {
            return;
        }
        if (!event.snapshot() && event.op() != Op.READ) {
            reachedStream.add(tp);
            kafka.seek(tp, record.offset());
            nextOffsets.put(key(tp), record.offset());
            return;
        }
        buffered.computeIfAbsent(event.tableId(), k -> new ArrayList<>()).add(new Row(tp, record.offset(), event));
        nextOffsets.put(key(tp), record.offset() + 1);
    }

    /** Applies what was read for a table, in transactions of at most {@code batchSize} rows. */
    private void flush(String table) throws SQLException {
        List<Row> rows = buffered.get(table);
        while (rows != null && !rows.isEmpty()) {
            int n = Math.min(batchSize, rows.size());
            List<Row> chunk = new ArrayList<>(rows.subList(0, n));
            rows.subList(0, n).clear();
            flushChunk(table, chunk);
        }
        buffered.remove(table);
    }

    private void flushChunk(String table, List<Row> rows) throws SQLException {
        List<Row> all = new ArrayList<>(waiting.getOrDefault(table, List.of()));
        all.addAll(rows);
        List<Row> remaining;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                List<Row> ordered = all;
                List<Row> notYet = List.of();
                List<SelfReference> refs = catalog.selfReferences(table);
                if (!refs.isEmpty()) {
                    List<List<Row>> split = orderByParents(table, all, refs);
                    ordered = split.get(0);
                    notYet = split.get(1);
                }
                List<Row> failed = writeAll(c, table, ordered);
                remaining = new ArrayList<>(notYet);
                remaining.addAll(failed);
                long newlyApplied = all.size() - remaining.size();
                positions.addSnapshotRows(c, table, newlyApplied);
                positions.save(c, new Position(transactionOffset, safeOffsets(table, remaining)));
                c.commit();
                applied.merge(table, newlyApplied, Long::sum);
                if (!refs.isEmpty()) {
                    Set<String> keys = loadedKeys.computeIfAbsent(table, k -> new HashSet<>());
                    String keyColumn = refs.get(0).keyColumn();
                    for (Row r : ordered) {
                        if (!failed.contains(r)) {
                            keys.add(r.event().after().get(keyColumn).asString());
                        }
                    }
                }
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e; // the run stops; the stored position says where to read from
            }
        }
        if (remaining.isEmpty()) {
            waiting.remove(table);
        } else {
            waiting.put(table, remaining);
        }
    }

    /**
     * The rows of a table with a self reference in an order in which every row comes after the row that it refers to, and the rows whose parent is
     * neither on the target nor in this list (they wait for a later batch). In memory, no insert has to fail: the rows of a table are spread over
     * the partitions, so a reply can come before its original, and a failing insert with a savepoint per row (what a database does for it) is
     * far too slow for hundreds of thousands of rows.
     */
    private List<List<Row>> orderByParents(String table, List<Row> all, List<SelfReference> refs) {
        Set<String> known = loadedKeys.computeIfAbsent(table, k -> new HashSet<>());
        String keyColumn = refs.get(0).keyColumn();
        List<Row> ready = new ArrayList<>();
        Set<String> readyKeys = new HashSet<>();
        List<Row> rest = all;
        boolean progress = true;
        while (progress && !rest.isEmpty()) {
            progress = false;
            List<Row> next = new ArrayList<>();
            for (Row row : rest) {
                if (parentsKnown(row, refs, known, readyKeys)) {
                    ready.add(row);
                    readyKeys.add(row.event().after().get(keyColumn).asString());
                    progress = true;
                } else {
                    next.add(row);
                }
            }
            rest = next;
        }
        return List.of(ready, rest);
    }

    private static boolean parentsKnown(Row row, List<SelfReference> refs, Set<String> known, Set<String> readyKeys) {
        String own = row.event().after().get(refs.get(0).keyColumn()).asString();
        for (SelfReference ref : refs) {
            JsonNode parent = row.event().after().get(ref.column());
            if (parent == null || parent.isNull()) {
                continue;
            }
            String key = parent.asString();
            if (!(key.equals(own) || known.contains(key) || readyKeys.contains(key))) {
                return false;
            }
        }
        return true;
    }

    /** All in one go (as JDBC batches, one round trip per few hundred rows); if a row of a self-referencing table finds its parent missing, row by row with a savepoint, several passes. */
    private List<Row> writeAll(Connection c, String table, List<Row> all) throws SQLException {
        Savepoint all1 = c.setSavepoint();
        try {
            writer.writeAll(c, all.stream().map(Row::event).toList(), 500);
            return List.of();
        } catch (SQLException e) {
            if (!catalog.isSelfReferencing(table) || !"23503".equals(e.getSQLState())) {
                throw e;
            }
            c.rollback(all1);
        }
        List<Row> remaining = all;
        boolean progress = true;
        while (progress && !remaining.isEmpty()) {
            progress = false;
            List<Row> next = new ArrayList<>();
            for (Row row : remaining) {
                Savepoint sp = c.setSavepoint();
                try {
                    writer.write(c, row.event());
                    progress = true;
                } catch (SQLException e) {
                    if (!"23503".equals(e.getSQLState())) {
                        throw e;
                    }
                    c.rollback(sp);
                    next.add(row);
                }
            }
            remaining = next;
        }
        return remaining;
    }

    /**
     * The next offsets that are safe to store: a row that has been read but is not applied (it waits for its parent, or it is in the buffer
     * of another table or a later batch) must be read again after a restart.
     */
    private Map<String, Long> safeOffsets(String table, List<Row> remaining) {
        Map<String, Long> result = new HashMap<>(nextOffsets);
        Map<String, Long> first = new HashMap<>();
        remaining.forEach(r -> first.merge(key(r.partition()), r.offset(), Math::min));
        waiting.forEach((t, rows) -> {
            if (!t.equals(table)) {
                rows.forEach(r -> first.merge(key(r.partition()), r.offset(), Math::min));
            }
        });
        buffered.values().forEach(rows -> rows.forEach(r -> first.merge(key(r.partition()), r.offset(), Math::min)));
        first.forEach((k, v) -> result.merge(k, v, Math::min));
        return result;
    }

    private void completeFinishedTables() throws SQLException {
        for (String table : catalog.loadOrder()) {
            if (complete.contains(table) || !ready(table)) {
                continue;
            }
            Long e = expected.get(table);
            if (e == null) {
                continue;
            }
            long done = applied.getOrDefault(table, 0L);
            if (done > e) {
                throw new IllegalStateException("The snapshot of " + table + " has " + done + " rows on the target but Debezium scanned " + e
                        + ": a second snapshot was taken (Kafka Connect restarted during it?), the run has to be repeated");
            }
            if (done == e && waiting.getOrDefault(table, List.of()).isEmpty() && buffered.getOrDefault(table, List.of()).isEmpty()) {
                try (Connection c = dataSource.getConnection()) {
                    positions.markSnapshotComplete(c, table, e);
                }
                complete.add(table);
                log.info("Snapshot of {} complete: {} rows", table, e);
            }
        }
    }

    /** Debezium creates the topic of a table with its first event; a table without rows has none. */
    private void discover() {
        Map<String, List<PartitionInfo>> topics = kafka.listTopics();
        List<TopicPartition> fresh = new ArrayList<>();
        for (Map.Entry<String, List<PartitionInfo>> e : topics.entrySet()) {
            String topic = e.getKey();
            boolean notifications = topic.equals(prefix + ".notifications");
            boolean table = topic.startsWith(prefix + ".") && catalog.loadOrder().contains(topic.substring(prefix.length() + 1));
            if (!notifications && !table) {
                continue;
            }
            for (PartitionInfo p : e.getValue()) {
                TopicPartition tp = new TopicPartition(p.topic(), p.partition());
                if (!assigned.contains(tp)) {
                    fresh.add(tp);
                }
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        assigned.addAll(fresh);
        kafka.assign(assigned);
        for (TopicPartition tp : fresh) {
            Long next = nextOffsets.get(key(tp));
            if (next != null && !tp.topic().equals(prefix + ".notifications")) {
                kafka.seek(tp, next);
            } else {
                kafka.seekToBeginning(List.of(tp));
            }
        }
    }

    /** The partitions of tables that are not ready, are complete, or have reached the stream do not deliver records. */
    private void updatePauses() {
        List<TopicPartition> pause = new ArrayList<>();
        List<TopicPartition> resume = new ArrayList<>();
        for (TopicPartition tp : assigned) {
            if (tp.topic().equals(prefix + ".notifications")) {
                resume.add(tp);
                continue;
            }
            String table = tp.topic().substring(prefix.length() + 1);
            if (ready(table) && !complete.contains(table) && !reachedStream.contains(tp)) {
                resume.add(tp);
            } else {
                pause.add(tp);
            }
        }
        kafka.pause(pause);
        kafka.resume(resume);
    }

    private static String key(TopicPartition tp) {
        return tp.topic() + "-" + tp.partition();
    }

    private static void sleep(Duration timeout) {
        try {
            Thread.sleep(timeout.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
