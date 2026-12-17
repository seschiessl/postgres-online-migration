package de.seschiessl.migrationconsumer.app;

import static de.seschiessl.migrationconsumer.apply.Events.USER_1;
import static de.seschiessl.migrationconsumer.apply.Events.json;
import static de.seschiessl.migrationconsumer.apply.Events.scanCompleted;
import static de.seschiessl.migrationconsumer.apply.Events.snapshotRow;
import static org.assertj.core.api.Assertions.assertThat;

import de.seschiessl.migrationconsumer.apply.KafkaClusterAccess;
import de.seschiessl.migrationconsumer.apply.TargetDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The whole application: the snapshot, then the stream, with the status that the script of the run reads. */
@SpringBootTest(properties = "management.endpoints.web.exposure.include=health")
class ConsumerApplicationTest {

    private static final String PREFIX = "i3app" + UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        TargetDatabase.reset();
        registry.add("spring.datasource.url", TargetDatabase.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", TargetDatabase.POSTGRES::getUsername);
        registry.add("spring.datasource.password", TargetDatabase.POSTGRES::getPassword);
        registry.add("consumer.run", () -> "app-test");
        registry.add("consumer.topic-prefix", () -> PREFIX);
        registry.add("consumer.discovery-millis", () -> "200");
        registry.add("consumer.kafka.bootstrap.servers", KafkaClusterAccess::bootstrapServers);
    }

    @Autowired
    ConsumerStatus status;

    @Test
    void loadsTheSnapshotAndThenAppliesTheStreamAndReportsTheMarkers() throws Exception {
        try (var cluster = KafkaClusterAccess.open()) {
            cluster.createTopic(PREFIX + ".notifications", 1);
            cluster.createTopic(PREFIX + ".transaction", 1);
            for (String t : List.of("app_user", "mailbox")) {
                cluster.createTopic(PREFIX + ".public." + t, 3);
            }
            cluster.createTopic(PREFIX + ".migration.marker", 3);
            String user2 = USER_1.replace("\"id\": 1", "\"id\": 2").replace("\"Ann\"", "\"Bob\"");
            cluster.send(PREFIX + ".public.app_user", "u1", snapshotRow("app_user", USER_1));
            cluster.send(PREFIX + ".public.app_user", "u2", snapshotRow("app_user", user2));
            for (String t : List.of("app_user", "mailbox", "folder", "label", "message", "message_recipient", "message_label", "attachment")) {
                cluster.send(PREFIX + ".notifications", "n", scanCompleted(t, t.equals("app_user") ? 2 : 0));
            }
            // the stream: a change of a user, then the start marker, then a change that is applied in strict mode
            cluster.transaction(PREFIX, 100, "app_user", json("u", "app_user", "null", user2.replace("Bob Example", "Bob Changed").replace("Ann Example", "Bob Changed"), 100, 1));
            cluster.transaction(PREFIX, 101, "migration.marker", json("c", "migration.marker", "null",
                    "{\"id\": 1, \"name\": \"start\", \"created_at\": \"2026-11-24T10:00:00Z\"}", 101, 1));
            cluster.transaction(PREFIX, 102, "app_user", json("u", "app_user", "null", user2.replace("Ann Example", "Bob Final"), 102, 1));

            long deadline = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < deadline && !(Long.valueOf(3).equals(status.view().get("transactions_applied")))) {
                Thread.sleep(200);
            }
        }

        Map<String, Object> view = status.view();
        assertThat(view.get("error")).as("error").isNull();
        assertThat(view.get("phase").toString()).isEqualTo("STREAM");
        assertThat(view.get("transactions_applied")).isEqualTo(3L);
        assertThat(view.get("mode")).isEqualTo("STRICT"); // after the start marker
        assertThat(view.get("markers").toString()).contains("start");
        assertThat(query("select count(*) from app_user")).isEqualTo("2");
        assertThat(query("select display_name from app_user where id = 2")).isEqualTo("Bob Final");
    }

    private static String query(String sql) throws Exception {
        try (Connection c = TargetDatabase.dataSource().getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
