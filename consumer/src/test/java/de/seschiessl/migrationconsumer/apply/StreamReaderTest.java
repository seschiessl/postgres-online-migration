package de.seschiessl.migrationconsumer.apply;

import static de.seschiessl.migrationconsumer.apply.Events.FOLDER_1;
import static de.seschiessl.migrationconsumer.apply.Events.MAILBOX_1;
import static de.seschiessl.migrationconsumer.apply.Events.USER_1;
import static de.seschiessl.migrationconsumer.apply.Events.json;
import static org.assertj.core.api.Assertions.assertThat;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The reader against a real Kafka broker and a real PostgreSQL 18: events as Debezium writes them, applied in the order of the commits. */
class StreamReaderTest {

    private String prefix;
    private KafkaCluster cluster;
    private DataSource ds;
    private Catalog catalog;
    private final List<KafkaConsumer<String, String>> consumers = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private final List<StreamReader.MarkerEvent> markers = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        TargetDatabase.reset();
        ds = TargetDatabase.dataSource();
        catalog = Catalog.load(ds, List.of("public"), List.of("public.flyway_schema_history"));
        prefix = "i3t" + UUID.randomUUID().toString().substring(0, 8);
        cluster = new KafkaCluster();
        cluster.createTopic(prefix + ".transaction", 1);
        for (String t : List.of("app_user", "mailbox")) {
            cluster.createTopic(prefix + ".public." + t, 3);
        }
        cluster.createTopic(prefix + ".migration.marker", 3);
    }

    @AfterEach
    void tearDown() {
        consumers.forEach(KafkaConsumer::close);
        cluster.close();
    }

    private StreamReader reader(Mode mode) {
        KafkaConsumer<String, String> consumer = KafkaCluster.newConsumer();
        consumers.add(consumer);
        PositionStore store = new PositionStore("run-1");
        TransactionApplier applier = new TransactionApplier(ds, catalog, new StatementBuilder(), store, 3, 10);
        return new StreamReader(consumer, prefix, catalog, ds, applier, store, mode, (tx, result, m, usedMode) -> {
            log.add(tx.txId() + ":" + usedMode + ":" + result.applied());
            markers.addAll(m);
        }, 200);
    }

    private void pollUntilApplied(StreamReader reader, int transactions) throws Exception {
        int done = 0;
        long deadline = System.currentTimeMillis() + 30_000;
        while (done < transactions && System.currentTimeMillis() < deadline) {
            done += reader.poll(Duration.ofMillis(200));
        }
        assertThat(done).as("transactions applied").isEqualTo(transactions);
    }

    @Test
    void appliesTransactionsInTheOrderOfTheirCommits() throws Exception {
        cluster.transaction(prefix, 100,
                "app_user", json("c", "app_user", "null", USER_1, 100, 1),
                "mailbox", json("c", "mailbox", "null", MAILBOX_1, 100, 2));
        cluster.transaction(prefix, 101,
                "mailbox", json("u", "mailbox", "null", MAILBOX_1.replace("\"used_bytes\": 0", "\"used_bytes\": 500"), 101, 1));
        StreamReader reader = reader(Mode.STRICT);

        pollUntilApplied(reader, 2);

        assertThat(log).containsExactly("100:STRICT:2", "101:STRICT:1");
        assertThat(query("select used_bytes from mailbox")).isEqualTo("500");
    }

    @Test
    void aRestartContinuesAndATransactionThatIsSentAgainIsSkipped() throws Exception {
        cluster.transaction(prefix, 100, "app_user", json("c", "app_user", "null", USER_1, 100, 1));
        StreamReader first = reader(Mode.STRICT);
        pollUntilApplied(first, 1);
        // the first reader is gone (a crash); a new one starts from the stored position
        cluster.transaction(prefix, 100, "app_user", json("c", "app_user", "null", USER_1.replace("Ann Example", "Older"), 100, 1)); // sent again
        cluster.transaction(prefix, 101, "app_user", json("u", "app_user", "null", USER_1.replace("Ann Example", "Ann Changed"), 101, 1));
        log.clear();

        StreamReader second = reader(Mode.STRICT);
        pollUntilApplied(second, 1);

        assertThat(log).containsExactly("101:STRICT:1");
        assertThat(query("select display_name from app_user")).isEqualTo("Ann Changed");
    }

    @Test
    void markersAreReportedAndRecordedWithTheirArrivalAndTheModeCanBeSwitched() throws Exception {
        String marker = "{\"id\": 1, \"name\": \"start\", \"created_at\": \"2026-11-24T10:00:00Z\"}";
        String probe = "{\"id\": 2, \"name\": \"probe\", \"created_at\": \"2026-11-24T10:00:01.250Z\"}";
        cluster.transaction(prefix, 100, "migration.marker", json("c", "migration.marker", "null", marker, 100, 1));
        cluster.transaction(prefix, 101, "app_user", json("c", "app_user", "null", USER_1, 101, 1),
                "migration.marker", json("c", "migration.marker", "null", probe, 101, 2));
        StreamReader reader = reader(Mode.TOLERANT);

        pollUntilApplied(reader, 2);

        assertThat(markers).extracting(StreamReader.MarkerEvent::name).containsExactly("start", "probe");
        assertThat(log).containsExactly("100:TOLERANT:0", "101:STRICT:1");
        // The rows of the marker table, not the table of the source: id, name, the time of the source, the arrival on the target.
        assertThat(query("select string_agg(id || ':' || name || ':' || to_char(created_at at time zone 'UTC', 'HH24:MI:SS.MS'), ',' order by id) from migration.marker"))
                .isEqualTo("1:start:10:00:00.000,2:probe:10:00:01.250");
        assertThat(query("select count(*) from migration.marker where arrived_at > created_at")).isEqualTo("2");
    }

    @Test
    void aMarkerSentAgainKeepsItsFirstArrival() throws Exception {
        String marker = "{\"id\": 7, \"name\": \"probe\", \"created_at\": \"2026-11-24T10:00:00Z\"}";
        cluster.transaction(prefix, 100, "migration.marker", json("c", "migration.marker", "null", marker, 100, 1));
        StreamReader first = reader(Mode.STRICT);
        pollUntilApplied(first, 1);
        String arrived = query("select arrived_at from migration.marker where id = 7");

        // after a crash Debezium sends it again in a new transaction id
        cluster.transaction(prefix, 101, "migration.marker", json("c", "migration.marker", "null", marker, 101, 1));
        pollUntilApplied(first, 1);

        assertThat(query("select count(*) || ':' || max(arrived_at) from migration.marker")).isEqualTo("1:" + arrived);
    }

    @Test
    void theModeThatIsRequestedTakesEffectBetweenTwoTransactionsAndTheStartMarkerDoesNotUndoIt() throws Exception {
        String marker = "{\"id\": 1, \"name\": \"start\", \"created_at\": \"2026-11-24T10:00:00Z\"}";
        cluster.transaction(prefix, 100, "app_user", json("c", "app_user", "null", USER_1, 100, 1));
        StreamReader reader = reader(Mode.STRICT);
        pollUntilApplied(reader, 1);

        reader.requestMode(Mode.TARGET_LEADS); // from another thread in the application
        cluster.transaction(prefix, 101, "migration.marker", json("c", "migration.marker", "null", marker, 101, 1));
        cluster.transaction(prefix, 102, "app_user", json("u", "app_user", "null", USER_1.replace("Ann Example", "Ann Changed"), 102, 1));
        pollUntilApplied(reader, 2);

        assertThat(reader.mode()).isEqualTo(Mode.TARGET_LEADS);
        assertThat(log).containsExactly("100:STRICT:1", "101:TARGET_LEADS:0", "102:TARGET_LEADS:1");
    }

    @Test
    void aTopicThatAppearsLaterIsPickedUp() throws Exception {
        StreamReader reader = reader(Mode.STRICT);
        cluster.transaction(prefix, 100, "app_user", json("c", "app_user", "null", USER_1, 100, 1), "mailbox", json("c", "mailbox", "null", MAILBOX_1, 100, 2));
        pollUntilApplied(reader, 1);

        // Debezium creates the topic of a table with its first event
        cluster.createTopic(prefix + ".public.folder", 3);
        cluster.transaction(prefix, 101, "folder", json("c", "folder", "null", FOLDER_1, 101, 1));
        pollUntilApplied(reader, 1);

        assertThat(query("select count(*) from folder")).isEqualTo("1");
    }

    private String query(String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
