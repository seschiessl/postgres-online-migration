package de.seschiessl.migrationconsumer.apply;

import static de.seschiessl.migrationconsumer.apply.Events.MAILBOX_1;
import static de.seschiessl.migrationconsumer.apply.Events.USER_1;
import static de.seschiessl.migrationconsumer.apply.Events.json;
import static de.seschiessl.migrationconsumer.apply.Events.scanCompleted;
import static de.seschiessl.migrationconsumer.apply.Events.snapshotRow;
import static org.assertj.core.api.Assertions.assertThat;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.Position;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SnapshotLoaderTest {

    private static final List<String> TABLES = List.of("app_user", "mailbox", "folder", "label", "message", "message_recipient", "message_label", "attachment");

    private String prefix;
    private KafkaCluster cluster;
    private DataSource ds;
    private Catalog catalog;
    private final List<KafkaConsumer<String, String>> consumers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        TargetDatabase.reset();
        ds = TargetDatabase.dataSource();
        catalog = Catalog.load(ds, List.of("public"), List.of("public.flyway_schema_history"));
        prefix = "i3s" + UUID.randomUUID().toString().substring(0, 8);
        cluster = new KafkaCluster();
        cluster.createTopic(prefix + ".notifications", 1);
        for (String t : List.of("app_user", "mailbox", "folder", "message")) {
            cluster.createTopic(prefix + ".public." + t, 3);
        }
    }

    @AfterEach
    void tearDown() {
        consumers.forEach(KafkaConsumer::close);
        cluster.close();
    }

    private SnapshotLoader loader() {
        KafkaConsumer<String, String> consumer = KafkaCluster.newConsumer();
        consumers.add(consumer);
        PositionStore store = new PositionStore("run-1");
        return new SnapshotLoader(consumer, prefix, catalog, ds, new RowWriter(catalog, new StatementBuilder()), store, 100, 200);
    }

    private void notifyCounts(Map<String, Long> rows) throws Exception {
        for (String t : TABLES) {
            cluster.send(prefix + ".notifications", "n", scanCompleted(t, rows.getOrDefault(t, 0L)));
        }
    }

    private boolean pollUntil(SnapshotLoader loader, java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            boolean done = loader.poll(Duration.ofMillis(200));
            if (done || condition.getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    @Test
    void loadsInTheOrderOfTheForeignKeysAndStopsAtTheFirstEventOfTheStream() throws Exception {
        // the children are in Kafka before their parents, and in a folder the child before its parent in the same partition
        cluster.send(prefix + ".public.mailbox", "m1", snapshotRow("mailbox", MAILBOX_1));
        cluster.send(prefix + ".public.mailbox", "m2", snapshotRow("mailbox", MAILBOX_1.replace("\"user_id\": 1", "\"user_id\": 2").replace("ann@", "bob@")));
        cluster.send(prefix + ".public.folder", "f", snapshotRow("folder", "{\"id\": 2, \"user_id\": 1, \"parent_id\": 1, \"name\": \"Child\", \"system\": false}"));
        cluster.send(prefix + ".public.folder", "f", snapshotRow("folder", "{\"id\": 1, \"user_id\": 1, \"parent_id\": null, \"name\": \"Root\", \"system\": false}"));
        cluster.send(prefix + ".public.app_user", "u1", snapshotRow("app_user", USER_1));
        cluster.send(prefix + ".public.app_user", "u2", snapshotRow("app_user", USER_1.replace("\"id\": 1", "\"id\": 2").replace("\"Ann\"", "\"Bob\"")));
        // the first event of the stream, behind the snapshot rows in the same partition
        var streamEvent = cluster.send(prefix + ".public.app_user", "u2", json("u", "app_user", "null", USER_1.replace("\"id\": 1", "\"id\": 2").replace("\"Ann\"", "\"Bob\""), 900, 1));
        notifyCounts(Map.of("app_user", 2L, "mailbox", 2L, "folder", 2L));

        SnapshotLoader loader = loader();
        assertThat(pollUntil(loader, () -> false)).isTrue();

        assertThat(loader.completeTables()).containsAll(catalog.loadOrder());
        assertThat(query("select count(*) from app_user")).isEqualTo("2");
        assertThat(query("select count(*) from mailbox")).isEqualTo("2");
        assertThat(query("select parent_id from folder where id = 2")).isEqualTo("1");
        assertThat(loader.rowsApplied()).containsEntry("public.app_user", 2L).containsEntry("public.folder", 2L);
        // the event of the stream was not applied; the stored position points at it, for the stream reader
        Position stored;
        try (Connection c = ds.getConnection()) {
            stored = new PositionStore("run-1").load(c);
        }
        assertThat(stored.nextOffsets()).containsEntry(prefix + ".public.app_user-" + streamEvent.partition(), streamEvent.offset());
    }

    @Test
    void aTableWaitsUntilItsParentsAreComplete() throws Exception {
        cluster.send(prefix + ".public.app_user", "u1", snapshotRow("app_user", USER_1));
        cluster.send(prefix + ".public.mailbox", "m1", snapshotRow("mailbox", MAILBOX_1));
        notifyCounts(Map.of("app_user", 2L, "mailbox", 1L)); // two users announced, one in Kafka so far

        SnapshotLoader loader = loader();
        for (int i = 0; i < 8; i++) {
            loader.poll(Duration.ofMillis(200));
        }
        assertThat(query("select count(*) from app_user")).isEqualTo("1");
        assertThat(query("select count(*) from mailbox")).as("mailbox must wait for app_user").isEqualTo("0");

        cluster.send(prefix + ".public.app_user", "u2", snapshotRow("app_user", USER_1.replace("\"id\": 1", "\"id\": 2").replace("\"Ann\"", "\"Bob\"")));
        assertThat(pollUntil(loader, () -> false)).isTrue();

        assertThat(query("select count(*) from mailbox")).isEqualTo("1");
    }

    @Test
    void aRestartContinuesWhereTheStoredPositionIs() throws Exception {
        cluster.send(prefix + ".public.app_user", "u1", snapshotRow("app_user", USER_1));
        cluster.send(prefix + ".public.app_user", "u2", snapshotRow("app_user", USER_1.replace("\"id\": 1", "\"id\": 2").replace("\"Ann\"", "\"Bob\"")));
        cluster.send(prefix + ".public.mailbox", "m1", snapshotRow("mailbox", MAILBOX_1));
        notifyCounts(Map.of("app_user", 2L, "mailbox", 1L));

        SnapshotLoader first = loader();
        pollUntil(first, () -> first.completeTables().contains("public.app_user"));
        // the first loader is gone; a new one reads the stored position and the stored counts
        SnapshotLoader second = loader();
        assertThat(pollUntil(second, () -> false)).isTrue();

        assertThat(query("select count(*) from app_user")).isEqualTo("2");
        assertThat(query("select count(*) from mailbox")).isEqualTo("1");
        assertThat(second.rowsApplied()).containsEntry("public.app_user", 2L);
    }

    @Test
    void loadsAHugeSelfReferencingTableInAnyOrderWithoutFailingInserts() throws Exception {
        int messages = 20_000;
        cluster.send(prefix + ".public.app_user", "u1", snapshotRow("app_user", USER_1));
        cluster.send(prefix + ".public.mailbox", "m1", snapshotRow("mailbox", MAILBOX_1));
        cluster.send(prefix + ".public.folder", "f", snapshotRow("folder", "{\"id\": 1, \"user_id\": 1, \"parent_id\": null, \"name\": \"Inbox\", \"system\": true}"));
        // The rows of the table are spread over three partitions by their keys, and in every partition they are in the order of their ids. A
        // message answers an earlier message (a lower id) that is mostly in another partition, so the loader meets many replies before their
        // originals: the case in which a database would have to fail an insert for every one of them.
        for (int id = 1; id <= messages; id++) {
            String replyTo = id > 1 ? String.valueOf(id - 1 - (id % 7)) : "null"; // 0 for id 2..7: no such message, null instead
            if ("0".equals(replyTo) || id - 1 - (id % 7) < 1) {
                replyTo = "null";
            }
            String row = "{\"id\": " + id + ", \"user_id\": 1, \"folder_id\": 1, \"in_reply_to\": " + replyTo + ", \"sender\": \"a@example.org\", \"subject\": \"s\", "
                    + "\"snippet\": null, \"body\": \"b\", \"headers\": \"{}\", \"received_at\": \"2026-11-24T10:00:00Z\", \"is_read\": false, "
                    + "\"is_starred\": false, \"has_attachments\": false, \"size_bytes\": 1, \"client_ref\": null}";
            cluster.sendAsync(prefix + ".public.message", String.valueOf(id), snapshotRow("message", row));
        }
        cluster.flush();
        notifyCounts(Map.of("app_user", 1L, "mailbox", 1L, "folder", 1L, "message", (long) messages));

        long start = System.currentTimeMillis();
        SnapshotLoader loader = loader();
        assertThat(pollUntil(loader, () -> false)).isTrue();
        long seconds = (System.currentTimeMillis() - start) / 1000;

        assertThat(query("select count(*) from message")).isEqualTo(String.valueOf(messages));
        assertThat(query("select count(*) from message where in_reply_to is not null")).isNotEqualTo("0");
        // The old way (an insert that fails, a savepoint, a retry for every reply that came too early) needed minutes for this.
        assertThat(seconds).as("seconds to load %d messages", messages).isLessThan(40);
    }

    private String query(String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
