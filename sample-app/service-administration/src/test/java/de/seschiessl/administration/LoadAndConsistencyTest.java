package de.seschiessl.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
class LoadAndConsistencyTest {

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        TestDatabases.register(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;

    StubMailbox stub;

    @BeforeEach
    void start() throws Exception {
        stub = new StubMailbox("mailbox_source");
        seed("source", 3);
    }

    @AfterEach
    void cleanUp() throws Exception {
        stub.close();
        try (Connection connection = TestDatabases.connect("mailbox_target", TestDatabases.POSTGRES.getUsername(), TestDatabases.POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS migration CASCADE");
        }
        for (String alias : new String[] {"source", "target"}) {
            mvc.perform(post("/api/v1/resets").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"database\":\"" + alias + "\",\"confirm\":\"RESET " + alias + "\"}")).andExpect(status().isOk());
        }
    }

    private JdbcClient owner(String alias) {
        return JdbcClient.create(new DriverManagerDataSource(
                "jdbc:postgresql://" + TestDatabases.POSTGRES.getHost() + ":" + TestDatabases.POSTGRES.getMappedPort(5432) + "/mailbox_" + alias,
                "mailbox", "mailbox"));
    }

    private void seed(String alias, long seed) throws Exception {
        String started = mvc.perform(post("/api/v1/seed-runs").contentType(MediaType.APPLICATION_JSON).content("""
                {"database":"%s","seed":%d,"profile":{"users":8,"meanMessagesPerUser":10,"bodyBytes":{"min":100,"max":1000},"attachmentBytes":{"min":100,"max":1000}}}
                """.formatted(alias, seed))).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        await("/api/v1/seed-runs/" + json.readTree(started).get("id").asString(), "completed");
    }

    private JsonNode await(String url, String... done) throws Exception {
        for (int i = 0; i < 1200; i++) {
            JsonNode node = json.readTree(mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            String state = node.get("status").asString();
            for (String wanted : done) {
                if (state.equals(wanted)) {
                    return node;
                }
            }
            if (state.equals("failed")) {
                throw new AssertionError("failed: " + node.path("error"));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no end for " + url);
    }

    private String startLoad(int seconds, double rate) throws Exception {
        String body = """
                {"baseUrl":"%s","scenario":{"arrivalRatePerSecond":%s,"duration":"PT%dS","warmup":"PT0S","users":{"sampleSize":8},
                 "mix":{"listMessages":30,"getMessage":20,"createMessage":30,"updateMessage":10,"deleteMessage":10},"requestTimeoutMs":2000,"seed":5}}
                """.formatted(stub.baseUrl(), rate, seconds);
        String started = mvc.perform(post("/api/v1/load-runs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return json.readTree(started).get("id").asString();
    }

    @Test
    void loadRunRecordsEveryRequestAndVerifiesTheWrites() throws Exception {
        String id = startLoad(3, 100);
        JsonNode run = await("/api/v1/load-runs/" + id, "completed", "stopped");
        assertThat(run.get("status").asString()).isEqualTo("completed");
        long requests = run.get("summary").get("requests").asLong();
        assertThat(requests).isBetween(290L, 310L); // open loop: 3 s at 100 per second, whatever the answers are
        assertThat(run.get("summary").get("failed").asLong()).as(run.get("summary").toString()).isZero();
        assertThat(run.get("summary").get("requestsByDatabase").get("quelle").asLong()).isEqualTo(requests);

        String csv = mvc.perform(get("/api/v1/load-runs/" + id + "/requests.csv")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String[] lines = csv.split("\n");
        assertThat(lines[0]).isEqualTo("zeit_utc,typ,endpunkt,status,latenz_ms,fehlercode,datenbank,datensatz_id");
        assertThat(lines.length - 1).isEqualTo((int) requests);
        assertThat(lines[1]).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z,(lesen|schreiben),\\w+,ok,[\\d.]+,,quelle,\\d*");

        mvc.perform(post("/api/v1/load-runs/" + id + "/events").contentType(MediaType.APPLICATION_JSON)
                .content("{\"event\":\"schreibstopp\",\"details\":\"test, with \\\"quotes\\\"\"}")).andExpect(status().isCreated());
        String events = mvc.perform(get("/api/v1/load-runs/" + id + "/events.csv")).andReturn().getResponse().getContentAsString();
        assertThat(events).startsWith("zeit_utc,ereignis,details\n").contains(",schreibstopp,\"test, with \"\"quotes\"\"\"");

        JsonNode verification = json.readTree(mvc.perform(post("/api/v1/load-runs/" + id + "/verifications")
                .contentType(MediaType.APPLICATION_JSON).content("{\"database\":\"source\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(verification.get("acknowledgedWrites").asLong()).isPositive();
        assertThat(verification.get("found").asLong()).isEqualTo(verification.get("acknowledgedWrites").asLong());
        assertThat(verification.get("missing").asLong()).isZero();
        assertThat(verification.get("duplicated").asLong()).isZero();
    }

    @Test
    void verificationFindsLostWritesAndTheFreezeIsCountedAsFailure() throws Exception {
        stub.loseWrites.set(true);
        String id = startLoad(2, 50);
        await("/api/v1/load-runs/" + id, "completed");
        JsonNode lost = json.readTree(mvc.perform(post("/api/v1/load-runs/" + id + "/verifications")
                .contentType(MediaType.APPLICATION_JSON).content("{\"database\":\"source\"}")).andReturn().getResponse().getContentAsString());
        assertThat(lost.get("missing").asLong()).isEqualTo(lost.get("acknowledgedWrites").asLong()).isPositive();

        stub.loseWrites.set(false);
        stub.refuseWrites.set(true);
        String frozen = startLoad(2, 50);
        JsonNode run = await("/api/v1/load-runs/" + frozen, "completed");
        assertThat(run.get("summary").get("errorsByCode").get("503").asLong()).isPositive();
        assertThat(run.get("summary").get("reads").get("failed").asLong()).isZero();
        assertThat(run.get("summary").get("writes").get("failed").asLong()).isEqualTo(run.get("summary").get("writes").get("requests").asLong());
    }

    @Test
    void anUnreachableServiceFailsTheRun() throws Exception {
        stub.close();
        String started = mvc.perform(post("/api/v1/load-runs").contentType(MediaType.APPLICATION_JSON).content("""
                {"baseUrl":"%s","scenario":{"arrivalRatePerSecond":5,"duration":"PT1S"}}""".formatted(stub.baseUrl())))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        JsonNode run = await("/api/v1/load-runs/" + json.readTree(started).get("id").asString(), "failed", "completed");
        assertThat(run.get("status").asString()).isEqualTo("failed");
    }

    @Test
    void consistencyCheckFindsWhatDiffers() throws Exception {
        seed("target", 1); // a different seed than the source: both are filled, the content differs
        String same = mvc.perform(post("/api/v1/consistency-checks").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceDatabase\":\"source\",\"targetDatabase\":\"target\",\"chunkSize\":100}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        JsonNode differs = await("/api/v1/consistency-checks/" + json.readTree(same).get("id").asString(), "completed");
        assertThat(differs.get("result").asString()).isEqualTo("deviation");

        // Make the target an exact copy of the source (the same seed on a reset target), then damage it step by step.
        mvc.perform(post("/api/v1/resets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"database\":\"target\",\"confirm\":\"RESET target\"}")).andExpect(status().isOk());
        seed("target", 3);
        JsonNode equal = check();
        assertThat(equal.get("result").asString()).as(equal.toString()).isEqualTo("ok");
        assertThat(equal.get("tables").size()).isEqualTo(8);

        JdbcClient target = owner("target");
        target.sql("DELETE FROM message WHERE id = 5").update();
        target.sql("UPDATE message SET subject = subject || '!' WHERE id = 7").update();
        target.sql("INSERT INTO message (user_id, folder_id, sender, subject) VALUES (1, 1, 'x@y.z', 'extra')").update();
        target.sql("SELECT setval('message_id_seq', 3, true)").query().singleRow();

        JsonNode broken = check();
        JsonNode message = null;
        for (JsonNode table : broken.get("tables")) {
            if (table.get("table").asString().equals("message")) {
                message = table;
            }
        }
        assertThat(message).isNotNull();
        assertThat(message.get("result").asString()).isEqualTo("deviation");
        assertThat(message.get("missingKeys").asLong()).isEqualTo(1);
        assertThat(message.get("additionalKeys").asLong()).isEqualTo(1);
        assertThat(message.get("checksumSource").asString()).isNotEqualTo(message.get("checksumTarget").asString());
        assertThat(message.get("sequenceOk").asBoolean()).isFalse();
        String csv = mvc.perform(get("/api/v1/consistency-checks/" + broken.get("id").asString() + "/konsistenz.csv")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).startsWith("tabelle,zeilen_quelle,zeilen_ziel,pruefsumme_quelle,pruefsumme_ziel,").contains("message,80,80,");
    }

    @Test
    void consistencyCheckCountsViolatedForeignKeys() throws Exception {
        seed("target", 3);
        try (Connection connection = TestDatabases.connect("mailbox_target", TestDatabases.POSTGRES.getUsername(), TestDatabases.POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            // Without the triggers of the foreign keys (what a replication with the role replica does), the parent row goes alone.
            statement.execute("SET session_replication_role = replica");
            statement.execute("DELETE FROM folder WHERE id = 1");
        }
        JsonNode result = check();
        long violations = 0;
        for (JsonNode table : result.get("tables")) {
            violations += table.path("fkViolations").asLong();
        }
        assertThat(violations).isPositive();
        assertThat(result.get("result").asString()).isEqualTo("deviation");
    }

    /** The table that the consumer of iteration 3b keeps on the target: the keys of the rows that the application wrote there. */
    private void createTargetWrites() throws Exception {
        try (Connection connection = TestDatabases.connect("mailbox_target", TestDatabases.POSTGRES.getUsername(), TestDatabases.POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA migration");
            statement.execute("CREATE TABLE migration.target_writes (table_name text NOT NULL, pk jsonb NOT NULL, PRIMARY KEY (table_name, pk))");
            statement.execute("GRANT USAGE ON SCHEMA migration TO administration");
            statement.execute("GRANT SELECT ON migration.target_writes TO administration");
        }
    }

    private void recordTargetWrite(String table, String pk) throws Exception {
        try (Connection connection = TestDatabases.connect("mailbox_target", TestDatabases.POSTGRES.getUsername(), TestDatabases.POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO migration.target_writes VALUES ('public." + table + "', '" + pk + "'::jsonb)");
        }
    }

    private static JsonNode table(JsonNode check, String name) {
        for (JsonNode table : check.get("tables")) {
            if (table.get("table").asString().equals(name)) {
                return table;
            }
        }
        throw new AssertionError("no table " + name + " in " + check);
    }

    @Test
    void consistencyCheckLeavesOutWhatTheApplicationWroteOnTheTarget() throws Exception {
        seed("target", 3); // the same data as the source
        createTargetWrites();
        JdbcClient target = owner("target");

        // What the application does on the target after the switch: an insert, an update, a delete, and an insert with a composite key.
        long inserted = target.sql("INSERT INTO message (user_id, folder_id, sender, subject) VALUES (1, 1, 'x@y.z', 'written on the target') RETURNING id")
                .query(Long.class).single();
        target.sql("UPDATE message SET subject = subject || '!' WHERE id = 7").update();
        target.sql("DELETE FROM message_recipient WHERE id = 3").update();
        var label = target.sql("""
                INSERT INTO message_label (message_id, label_id)
                SELECT m.id, l.id FROM message m JOIN label l ON l.user_id = m.user_id
                WHERE NOT EXISTS (SELECT 1 FROM message_label x WHERE x.message_id = m.id AND x.label_id = l.id)
                ORDER BY m.id, l.id LIMIT 1 RETURNING message_id, label_id""").query().singleRow();
        recordTargetWrite("message", "{\"id\": " + inserted + "}");
        recordTargetWrite("message", "{\"id\": 7}");
        recordTargetWrite("message_recipient", "{\"id\": 3}");
        recordTargetWrite("message_label", "{\"message_id\": " + label.get("message_id") + ", \"label_id\": " + label.get("label_id") + "}");

        assertThat(check(false).get("result").asString()).isEqualTo("deviation");

        JsonNode left = check(true);
        assertThat(left.get("result").asString()).as(left.toString()).isEqualTo("ok");
        assertThat(table(left, "message").get("excludedKeys").asLong()).isEqualTo(2);
        assertThat(table(left, "message_recipient").get("excludedKeys").asLong()).isEqualTo(1);
        assertThat(table(left, "message_label").get("excludedKeys").asLong()).isEqualTo(1);
        assertThat(table(left, "folder").get("excludedKeys").asLong()).isZero();
        assertThat(table(left, "message").get("rowsSource").asLong()).isEqualTo(table(left, "message").get("rowsTarget").asLong());
        String csv = mvc.perform(get("/api/v1/consistency-checks/" + left.get("id").asString() + "/konsistenz.csv")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("sequenz_ok,ergebnis,ausgeschlossene_schluessel\n").contains("message_label,").contains(",ok,1\n");

        // A row that the application changed but that is not in target_writes is still a deviation: the option is no way to hide differences.
        target.sql("UPDATE message SET subject = subject || '?' WHERE id = 9").update();
        JsonNode unrecorded = check(true);
        assertThat(unrecorded.get("result").asString()).isEqualTo("deviation");
        assertThat(table(unrecorded, "message").get("result").asString()).isEqualTo("deviation");
        assertThat(table(unrecorded, "message").get("missingKeys").asLong()).isZero();
        assertThat(table(unrecorded, "message").get("additionalKeys").asLong()).isZero();
    }

    @Test
    void theOptionIsOffByDefaultAndFailsWithoutTheTableOfTheTarget() throws Exception {
        seed("target", 3);
        JsonNode plain = check(false);
        assertThat(table(plain, "message").has("excludedKeys")).isFalse();

        String started = mvc.perform(post("/api/v1/consistency-checks").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceDatabase\":\"source\",\"targetDatabase\":\"target\",\"excludeTargetWrites\":true}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        JsonNode failed = await("/api/v1/consistency-checks/" + json.readTree(started).get("id").asString(), "failed", "completed");
        assertThat(failed.get("status").asString()).isEqualTo("failed");
        assertThat(failed.get("error").asString()).contains("migration.target_writes");
    }

    @Test
    void consistencyCheckReadsTheTargetInTheExportedSnapshot() throws Exception {
        seed("target", 3); // the same data as the source
        createTargetWrites();
        JdbcClient target = owner("target");

        // Before the export: a write of the application that the trigger recorded in target_writes.
        target.sql("UPDATE message SET subject = subject || '!' WHERE id = 7").update();
        recordTargetWrite("message", "{\"id\": 7}");

        // The session of the migration procedure exports the snapshot and stays open until the check has finished (iteration 3b, C1).
        try (Connection exporting = TestDatabases.connect("mailbox_target", TestDatabases.POSTGRES.getUsername(), TestDatabases.POSTGRES.getPassword())) {
            exporting.setAutoCommit(false);
            exporting.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            String snapshot;
            try (Statement statement = exporting.createStatement(); var rows = statement.executeQuery("SELECT pg_export_snapshot()")) {
                rows.next();
                snapshot = rows.getString(1);
            }

            // After the export the triggers are gone: a write of the application in a third session, not in target_writes.
            long inserted = target.sql("INSERT INTO message (user_id, folder_id, sender, subject) VALUES (1, 1, 'x@y.z', 'after the export') RETURNING id")
                    .query(Long.class).single();
            target.sql("UPDATE message SET subject = subject || '?' WHERE id = 9").update();

            JsonNode now = check(true, null);
            assertThat(now.get("result").asString()).isEqualTo("deviation");
            assertThat(table(now, "message").get("additionalKeys").asLong()).isEqualTo(1);

            JsonNode inSnapshot = check(true, snapshot);
            assertThat(inSnapshot.get("result").asString()).as(inSnapshot.toString()).isEqualTo("ok");
            assertThat(table(inSnapshot, "message").get("excludedKeys").asLong()).isEqualTo(1);
            assertThat(table(inSnapshot, "message").get("rowsTarget").asLong()).isEqualTo(table(now, "message").get("rowsTarget").asLong() - 1);
            assertThat(inSnapshot.get("request").get("targetSnapshot").asString()).isEqualTo(snapshot);
            assertThat(target.sql("SELECT count(*) FROM message WHERE id = ?").param(inserted).query(Long.class).single()).isEqualTo(1);

            exporting.commit();

            // The exporting transaction has ended: the snapshot cannot be imported any more, and the check says why.
            String started = mvc.perform(post("/api/v1/consistency-checks").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"sourceDatabase\":\"source\",\"targetDatabase\":\"target\",\"targetSnapshot\":\"" + snapshot + "\"}"))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            JsonNode gone = await("/api/v1/consistency-checks/" + json.readTree(started).get("id").asString(), "failed", "completed");
            assertThat(gone.get("status").asString()).isEqualTo("failed");
            assertThat(gone.get("error").asString()).contains("cannot be imported");
        }
    }

    @Test
    void aTargetSnapshotThatIsNoSnapshotIdIsRefused() throws Exception {
        mvc.perform(post("/api/v1/consistency-checks").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceDatabase\":\"source\",\"targetDatabase\":\"target\",\"targetSnapshot\":\"1'; DROP TABLE message; --\"}"))
                .andExpect(status().isBadRequest());
    }

    private JsonNode check() throws Exception {
        return check(false);
    }

    private JsonNode check(boolean excludeTargetWrites) throws Exception {
        return check(excludeTargetWrites, null);
    }

    private JsonNode check(boolean excludeTargetWrites, String targetSnapshot) throws Exception {
        String started = mvc.perform(post("/api/v1/consistency-checks").contentType(MediaType.APPLICATION_JSON)
                .content("{\"sourceDatabase\":\"source\",\"targetDatabase\":\"target\",\"chunkSize\":100,\"excludeTargetWrites\":" + excludeTargetWrites
                        + (targetSnapshot == null ? "" : ",\"targetSnapshot\":\"" + targetSnapshot + "\"") + "}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        return await("/api/v1/consistency-checks/" + json.readTree(started).get("id").asString(), "completed");
    }
}
