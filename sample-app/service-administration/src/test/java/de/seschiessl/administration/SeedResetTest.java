package de.seschiessl.administration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
class SeedResetTest {

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        TestDatabases.register(registry);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;

    /** Direct access as the owner (not as the administration role) to look at the data. */
    private JdbcClient owner(String alias) {
        var dataSource = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:postgresql://" + TestDatabases.POSTGRES.getHost() + ":" + TestDatabases.POSTGRES.getMappedPort(5432) + "/mailbox_" + alias,
                "mailbox", "mailbox");
        return JdbcClient.create(dataSource);
    }

    @AfterEach
    void reset() throws Exception {
        for (String alias : new String[] {"source", "target"}) {
            mvc.perform(post("/api/v1/resets").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"database\":\"" + alias + "\",\"confirm\":\"RESET " + alias + "\"}")).andExpect(status().isOk());
        }
    }

    private JsonNode seed(String alias, int users, double mean, long seed) throws Exception {
        String body = """
                {"database":"%s","seed":%d,"profile":{"users":%d,"meanMessagesPerUser":%s,
                 "bodyBytes":{"min":200,"max":2000},"attachmentBytes":{"min":100,"max":5000}}}
                """.formatted(alias, seed, users, mean);
        String started = mvc.perform(post("/api/v1/seed-runs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(started).get("id").asString();
        for (int i = 0; i < 600; i++) {
            JsonNode run = json.readTree(mvc.perform(get("/api/v1/seed-runs/" + id)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            String state = run.get("status").asString();
            if (!state.equals("queued") && !state.equals("running")) {
                assertThat(state).as("status, error: %s", run.path("error")).isEqualTo("completed");
                return run;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("The seed run did not finish");
    }

    @Test
    void seedsConsistentData() throws Exception {
        JsonNode run = seed("source", 60, 20, 7);
        JdbcClient db = owner("source");

        assertThat(db.sql("SELECT count(*) FROM app_user").query(Long.class).single()).isEqualTo(60);
        assertThat(db.sql("SELECT count(*) FROM mailbox").query(Long.class).single()).isEqualTo(60);
        assertThat(db.sql("SELECT count(*) FROM folder").query(Long.class).single()).isEqualTo(60 * 7);
        assertThat(db.sql("SELECT count(*) FROM label").query(Long.class).single()).isEqualTo(60 * 5);
        long messages = db.sql("SELECT count(*) FROM message").query(Long.class).single();
        assertThat(messages).isEqualTo(1200);
        assertThat(run.get("rowsWritten").get("message").asLong()).isEqualTo(1200);
        assertThat(db.sql("SELECT count(*) FROM message_recipient").query(Long.class).single()).isGreaterThanOrEqualTo(1200);
        assertThat(db.sql("SELECT count(*) FROM attachment").query(Long.class).single()).isPositive();
        assertThat(db.sql("SELECT count(*) FROM message_label").query(Long.class).single()).isPositive();
        assertThat(db.sql("SELECT count(*) FROM message WHERE in_reply_to IS NOT NULL").query(Long.class).single()).isPositive();
        // A reply points to an earlier message of the same user.
        assertThat(db.sql("SELECT count(*) FROM message m JOIN message p ON p.id = m.in_reply_to WHERE p.user_id <> m.user_id OR p.id >= m.id")
                .query(Long.class).single()).isZero();
        // The users with the smallest rank have the most messages (skew), every user has a mailbox with the counters of the messages.
        assertThat(db.sql("SELECT count(*) FROM message WHERE user_id = 1").query(Long.class).single())
                .isGreaterThan(db.sql("SELECT count(*) FROM message WHERE user_id = 60").query(Long.class).single());
        assertThat(db.sql("SELECT count(*) FROM mailbox mb WHERE message_count <> (SELECT count(*) FROM message m WHERE m.user_id = mb.user_id)")
                .query(Long.class).single()).isZero();
        // The sequences are behind the highest id: the application can go on writing.
        long next = db.sql("INSERT INTO message (user_id, folder_id, sender, subject) VALUES (1, 1, 'a@b.c', 's') RETURNING id")
                .query(Long.class).single();
        assertThat(next).isEqualTo(1201);
    }

    @Test
    void sameSeedSameData() throws Exception {
        String checksum = "SELECT md5(string_agg(m::text, '|' ORDER BY id)) FROM message m";
        seed("source", 40, 15, 3);
        String first = owner("source").sql(checksum).query(String.class).single();
        seed("target", 40, 15, 3);
        assertThat(owner("target").sql(checksum).query(String.class).single()).isEqualTo(first);
    }

    @Test
    void refusesToSeedANonEmptyDatabase() throws Exception {
        seed("source", 10, 5, 1);
        mvc.perform(post("/api/v1/seed-runs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"database\":\"source\",\"profile\":{\"users\":5,\"meanMessagesPerUser\":2}}"))
                .andExpect(status().isConflict());
    }

    @Test
    void resetNeedsTheConfirmationAndRestartsTheSequences() throws Exception {
        seed("source", 10, 5, 1);
        mvc.perform(post("/api/v1/resets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"database\":\"source\",\"confirm\":\"yes\"}")).andExpect(status().isBadRequest());
        assertThat(owner("source").sql("SELECT count(*) FROM message").query(Long.class).single()).isEqualTo(50);

        mvc.perform(post("/api/v1/resets").contentType(MediaType.APPLICATION_JSON)
                .content("{\"database\":\"source\",\"confirm\":\"RESET source\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tables.length()").value(8));
        assertThat(owner("source").sql("SELECT count(*) FROM message").query(Long.class).single()).isZero();
        // The history of the schema is not touched, the identity starts at 1 again.
        long id = owner("source").sql("INSERT INTO app_user (username, display_name) VALUES ('a', 'A') RETURNING id").query(Long.class).single();
        assertThat(id).isEqualTo(1);
    }

    @Test
    void statsCountTheRows() throws Exception {
        seed("source", 10, 5, 1);
        mvc.perform(get("/api/v1/databases/source/stats?exact=true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sizeBytes").isNumber())
                .andExpect(jsonPath("$.tables[?(@.name=='message')].rows").value(50))
                .andExpect(jsonPath("$.sequences[?(@.name=='message_id_seq')].lastValue").value(50));
        mvc.perform(get("/api/v1/databases/unknown/stats")).andExpect(status().isNotFound());
    }
}
