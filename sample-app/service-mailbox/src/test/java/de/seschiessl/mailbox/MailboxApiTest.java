package de.seschiessl.mailbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The service against a real PostgreSQL 18, with the schema of Flyway. */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
class MailboxApiTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18");

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;
    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void liftTheWriteFreeze() throws Exception {
        mvc.perform(put("/api/v1/ops/write-freeze").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"));
    }

    // --- users -------------------------------------------------------------------------------------------

    @Test
    void creatingAUserCreatesTheMailboxAndTheSystemFolders() throws Exception {
        String name = unique("anna");
        long userId = createUser(name);

        mvc.perform(get("/api/v1/users/{id}/mailbox", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.address").value(name + "@mail.example"))
                .andExpect(jsonPath("$.messageCount").value(0));
        JsonNode folders = body(get("/api/v1/users/{id}/folders", userId));
        List<String> names = new ArrayList<>();
        folders.forEach(folder -> names.add(folder.get("name").asString()));
        assertThat(names).containsExactly("Inbox", "Sent", "Drafts", "Trash", "Archive");
        assertThat(folders.get(0).get("system").asBoolean()).isTrue();
    }

    @Test
    void aUsernameIsUniqueIgnoringTheCase() throws Exception {
        String name = unique("Bernd");
        createUser(name);
        mvc.perform(post("/api/v1/users").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"displayName\":\"Other\"}".formatted(name.toUpperCase())))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value("urn:mailbox:problem:conflict"));
    }

    @Test
    void usersAreListedInPagesById() throws Exception {
        for (int i = 0; i < 5; i++) {
            createUser(unique("page"));
        }
        JsonNode first = body(get("/api/v1/users?limit=2"));
        assertThat(first.get("items")).hasSize(2);
        String cursor = first.get("nextCursor").asString();
        JsonNode second = body(get("/api/v1/users?limit=2&cursor=" + cursor));
        assertThat(second.get("items").get(0).get("id").asLong()).isGreaterThan(first.get("items").get(1).get("id").asLong());
    }

    @Test
    void deletingAUserRemovesEverythingOfTheUser() throws Exception {
        long userId = createUser(unique("clara"));
        long labelId = createLabel(userId, "work");
        long messageId = createMessage(userId, message("Hello", "text", "ref-1", List.of(labelId), null, null));
        addAttachment(userId, messageId, "a.txt", "content".getBytes());

        mvc.perform(delete("/api/v1/users/{id}", userId)).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/users/{id}", userId)).andExpect(status().isNotFound());
        for (String table : List.of("mailbox", "folder", "label", "message")) {
            long rows = jdbc.sql("SELECT count(*) FROM " + table + " WHERE user_id = :id").param("id", userId).query(Long.class).single();
            assertThat(rows).as(table).isZero();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM message_recipient WHERE message_id = :id").param("id", messageId).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM attachment WHERE message_id = :id").param("id", messageId).query(Long.class).single()).isZero();
    }

    // --- messages ----------------------------------------------------------------------------------------

    @Test
    void aMessageIsStoredWithRecipientsLabelsAndHeadersAndKeepsTheCountersRight() throws Exception {
        long userId = createUser(unique("dora"));
        long labelId = createLabel(userId, "invoices");

        long messageId = createMessage(userId, message("Invoice 17", "Please pay the invoice.", "ref-17", List.of(labelId), null, null));

        JsonNode stored = body(get("/api/v1/users/{u}/messages/{m}", userId, messageId));
        assertThat(stored.get("subject").asString()).isEqualTo("Invoice 17");
        assertThat(stored.get("clientRef").asString()).isEqualTo("ref-17");
        assertThat(stored.get("read").asBoolean()).isFalse();
        assertThat(stored.get("recipients")).hasSize(2);
        assertThat(stored.get("recipients").get(0).get("kind").asString()).isEqualTo("to");
        assertThat(stored.get("labelIds").get(0).asLong()).isEqualTo(labelId);
        assertThat(stored.get("headers").get("X-Mailer").asString()).isEqualTo("test");
        assertThat(stored.get("snippet").asString()).startsWith("Please pay");

        JsonNode mailbox = body(get("/api/v1/users/{u}/mailbox", userId));
        assertThat(mailbox.get("messageCount").asLong()).isEqualTo(1);
        assertThat(mailbox.get("unreadCount").asLong()).isEqualTo(1);
        assertThat(mailbox.get("usedBytes").asLong()).isEqualTo(stored.get("sizeBytes").asLong()).isPositive();

        // read: one unread less, the same message count
        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, messageId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"read\":true,\"starred\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true))
                .andExpect(jsonPath("$.starred").value(true));
        assertThat(body(get("/api/v1/users/{u}/mailbox", userId)).get("unreadCount").asLong()).isZero();

        // delete: everything back to zero
        mvc.perform(delete("/api/v1/users/{u}/messages/{m}", userId, messageId)).andExpect(status().isNoContent());
        mailbox = body(get("/api/v1/users/{u}/mailbox", userId));
        assertThat(mailbox.get("messageCount").asLong()).isZero();
        assertThat(mailbox.get("usedBytes").asLong()).isZero();
        mvc.perform(get("/api/v1/users/{u}/messages/{m}", userId, messageId)).andExpect(status().isNotFound());
    }

    @Test
    void aClientRefExistsOncePerMailbox() throws Exception {
        long userId = createUser(unique("emil"));
        createMessage(userId, message("One", "text", "same", List.of(), null, null));
        mvc.perform(post("/api/v1/users/{u}/messages", userId).contentType(MediaType.APPLICATION_JSON)
                        .content(message("Two", "text", "same", List.of(), null, null)))
                .andExpect(status().isConflict());
        // another mailbox may use it
        long other = createUser(unique("fritz"));
        createMessage(other, message("One", "text", "same", List.of(), null, null));
    }

    @Test
    void aMessageCanBeMovedAndRelabelledAndOnlyIntoOwnFoldersAndLabels() throws Exception {
        long userId = createUser(unique("gerd"));
        long otherUser = createUser(unique("hanna"));
        long archive = folderId(userId, "Archive");
        long foreignFolder = folderId(otherUser, "Inbox");
        long label = createLabel(userId, "a");
        long messageId = createMessage(userId, message("Move me", "text", null, List.of(), null, null));

        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, messageId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folderId\":%d,\"labelIds\":[%d]}".formatted(archive, label)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.folderId").value(archive))
                .andExpect(jsonPath("$.labelIds[0]").value(label));
        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, messageId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folderId\":%d}".formatted(foreignFolder)))
                .andExpect(status().isNotFound());
        // a patch without labelIds does not touch them, an empty list removes them
        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, messageId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"starred\":true}"))
                .andExpect(jsonPath("$.labelIds[0]").value(label));
        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, messageId).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"labelIds\":[]}"))
                .andExpect(jsonPath("$.labelIds").isEmpty());
        // another user cannot see it
        mvc.perform(get("/api/v1/users/{u}/messages/{m}", otherUser, messageId)).andExpect(status().isNotFound());
    }

    @Test
    void anAnswerReferencesTheMessageAndSurvivesItsDeletion() throws Exception {
        long userId = createUser(unique("ida"));
        long original = createMessage(userId, message("Question", "text", null, List.of(), null, null));
        long answer = createMessage(userId, message("Re: Question", "text", null, List.of(), original, null));
        assertThat(body(get("/api/v1/users/{u}/messages/{m}", userId, answer)).get("inReplyTo").asLong()).isEqualTo(original);

        mvc.perform(delete("/api/v1/users/{u}/messages/{m}", userId, original)).andExpect(status().isNoContent());
        assertThat(body(get("/api/v1/users/{u}/messages/{m}", userId, answer)).has("inReplyTo")).isFalse();

        mvc.perform(post("/api/v1/users/{u}/messages", userId).contentType(MediaType.APPLICATION_JSON)
                        .content(message("Bad", "text", null, List.of(), 999999999L, null)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void messagesAreListedNewestFirstInPagesWithoutGapsOrDuplicates() throws Exception {
        long userId = createUser(unique("jan"));
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        for (int i = 0; i < 120; i++) {
            // two messages share every time: the id decides
            createMessage(userId, message("m" + i, "text", null, List.of(), null, start.plusSeconds(i / 2)));
        }

        List<Long> ids = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = body(get("/api/v1/users/{u}/messages?limit=50" + (cursor == null ? "" : "&cursor=" + cursor), userId));
            page.get("items").forEach(item -> ids.add(item.get("id").asLong()));
            cursor = page.has("nextCursor") ? page.get("nextCursor").asString() : null;
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(ids).hasSize(120).doesNotHaveDuplicates();
        // the newest messages first: m119 is the newest, in the list before m118 (same time, lower id)
        JsonNode firstPage = body(get("/api/v1/users/{u}/messages?limit=2", userId));
        assertThat(firstPage.get("items").get(0).get("subject").asString()).isEqualTo("m119");
        assertThat(firstPage.get("items").get(1).get("subject").asString()).isEqualTo("m118");
    }

    @Test
    void theListCanBeFilteredByFolderLabelAndUnread() throws Exception {
        long userId = createUser(unique("karl"));
        long archive = folderId(userId, "Archive");
        long label = createLabel(userId, "x");
        long inInbox = createMessage(userId, message("inbox", "text", null, List.of(), null, null));
        long inArchive = createMessage(userId, message("archive", "text", null, List.of(label), null, null));
        mvc.perform(patch("/api/v1/users/{u}/messages/{m}", userId, inArchive).contentType(MediaType.APPLICATION_JSON)
                .content("{\"folderId\":%d,\"read\":true}".formatted(archive)));

        assertThat(ids(body(get("/api/v1/users/{u}/messages?folderId=" + archive, userId)))).containsExactly(inArchive);
        assertThat(ids(body(get("/api/v1/users/{u}/messages?labelId=" + label, userId)))).containsExactly(inArchive);
        assertThat(ids(body(get("/api/v1/users/{u}/messages?unread=true", userId)))).containsExactly(inInbox);
    }

    @Test
    void searchFindsTheSubjectAndTheText() throws Exception {
        long userId = createUser(unique("lena"));
        long bySubject = createMessage(userId, message("Quarterly report", "nothing", null, List.of(), null, null));
        long byBody = createMessage(userId, message("Hello", "see the REPORT attached", null, List.of(), null, null));
        createMessage(userId, message("Lunch", "pizza", null, List.of(), null, null));

        JsonNode found = body(get("/api/v1/users/{u}/messages/search?q=report", userId));
        List<Long> ids = new ArrayList<>();
        found.forEach(item -> ids.add(item.get("id").asLong()));
        assertThat(ids).containsExactlyInAnyOrder(bySubject, byBody);

        mvc.perform(get("/api/v1/users/{u}/messages/search?q=re", userId)).andExpect(status().isBadRequest());
        // % and _ are text, not wildcards
        assertThat(body(get("/api/v1/users/{u}/messages/search?q=%25%25%25", userId))).isEmpty();
    }

    // --- folders, labels, attachments ----------------------------------------------------------------------

    @Test
    void foldersCanBeCreatedRenamedAndDeletedWithTheirMessages() throws Exception {
        long userId = createUser(unique("max"));
        JsonNode created = body(post("/api/v1/users/{u}/folders", userId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Projects\"}"));
        long projects = created.get("id").asLong();
        JsonNode child = body(post("/api/v1/users/{u}/folders", userId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Thesis\",\"parentId\":%d}".formatted(projects)));
        long thesis = child.get("id").asLong();
        createMessage(userId, message("a", "text", null, List.of(), null, null, thesis));
        createMessage(userId, message("b", "text", null, List.of(), null, null, projects));
        assertThat(body(get("/api/v1/users/{u}/mailbox", userId)).get("messageCount").asLong()).isEqualTo(2);

        mvc.perform(patch("/api/v1/users/{u}/folders/{f}", userId, projects).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Work\"}"))
                .andExpect(jsonPath("$.name").value("Work"))
                .andExpect(jsonPath("$.messageCount").value(1));
        mvc.perform(patch("/api/v1/users/{u}/folders/{f}", userId, folderId(userId, "Inbox")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\"}")).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/users/{u}/folders", userId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Work\"}")).andExpect(status().isConflict());

        // deleting the folder takes the sub-folder and both messages, and the counters follow
        mvc.perform(delete("/api/v1/users/{u}/folders/{f}", userId, projects)).andExpect(status().isNoContent());
        JsonNode mailbox = body(get("/api/v1/users/{u}/mailbox", userId));
        assertThat(mailbox.get("messageCount").asLong()).isZero();
        assertThat(mailbox.get("usedBytes").asLong()).isZero();
        mvc.perform(delete("/api/v1/users/{u}/folders/{f}", userId, folderId(userId, "Inbox"))).andExpect(status().isConflict());
    }

    @Test
    void anAttachmentIsStoredAndReturnedByteForByteAndCountsAsUsedSpace() throws Exception {
        long userId = createUser(unique("nina"));
        long messageId = createMessage(userId, message("With file", "text", null, List.of(), null, null));
        long before = body(get("/api/v1/users/{u}/mailbox", userId)).get("usedBytes").asLong();
        byte[] content = new byte[100_000];
        new java.util.Random(7).nextBytes(content);

        long attachmentId = addAttachment(userId, messageId, "random.bin", content);

        byte[] returned = mvc.perform(get("/api/v1/users/{u}/messages/{m}/attachments/{a}", userId, messageId, attachmentId))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(returned).isEqualTo(content);
        JsonNode message = body(get("/api/v1/users/{u}/messages/{m}", userId, messageId));
        assertThat(message.get("hasAttachments").asBoolean()).isTrue();
        assertThat(message.get("attachments").get(0).get("filename").asString()).isEqualTo("random.bin");
        assertThat(body(get("/api/v1/users/{u}/mailbox", userId)).get("usedBytes").asLong()).isEqualTo(before + 100_000);
    }

    @Test
    void labelsAreUniquePerUser() throws Exception {
        long userId = createUser(unique("otto"));
        createLabel(userId, "same");
        mvc.perform(post("/api/v1/users/{u}/labels", userId).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"same\"}"))
                .andExpect(status().isConflict());
        assertThat(body(get("/api/v1/users/{u}/labels", userId))).hasSize(1);
    }

    // --- operations ----------------------------------------------------------------------------------------

    @Test
    void everyAnswerCarriesTheRoleOfTheDatabaseAlsoTheFailedOnes() throws Exception {
        mvc.perform(get("/api/v1/users/999999999")).andExpect(status().isNotFound()).andExpect(header().string("X-Database", "source"));
        mvc.perform(get("/api/v1/users?limit=0")).andExpect(status().isBadRequest()).andExpect(header().string("X-Database", "source"));
        mvc.perform(get("/api/v1/ops/status")).andExpect(jsonPath("$.database").value("source")).andExpect(jsonPath("$.writeFreeze").value(false));
    }

    @Test
    void theWriteFreezeRefusesWritesButNotReadsAndCanBeLifted() throws Exception {
        long userId = createUser(unique("paul"));

        mvc.perform(put("/api/v1/ops/write-freeze").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true,\"retryAfterSeconds\":7}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.writeFreeze").value(true))
                .andExpect(jsonPath("$.writeFreezeSince").exists());

        mvc.perform(post("/api/v1/users/{u}/messages", userId).contentType(MediaType.APPLICATION_JSON)
                        .content(message("Refused", "text", null, List.of(), null, null)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "7"))
                .andExpect(header().string("X-Database", "source"))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value("urn:mailbox:problem:write-freeze"));
        mvc.perform(delete("/api/v1/users/{u}", userId)).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/v1/users/{u}/messages", userId)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/users/{u}/mailbox", userId)).andExpect(jsonPath("$.messageCount").value(0));

        mvc.perform(put("/api/v1/ops/write-freeze").contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(jsonPath("$.writeFreeze").value(false));
        createMessage(userId, message("Accepted", "text", null, List.of(), null, null));
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private JsonNode body(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString());
    }

    private long createUser(String username) throws Exception {
        return body(post("/api/v1/users").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"displayName\":\"%s\"}".formatted(username, username))).get("id").asLong();
    }

    private long createLabel(long userId, String name) throws Exception {
        return body(post("/api/v1/users/{u}/labels", userId).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"%s\",\"color\":\"#336699\"}".formatted(name))).get("id").asLong();
    }

    private long folderId(long userId, String name) throws Exception {
        for (JsonNode folder : body(get("/api/v1/users/{u}/folders", userId))) {
            if (folder.get("name").asString().equals(name)) {
                return folder.get("id").asLong();
            }
        }
        throw new AssertionError("no folder " + name);
    }

    private long createMessage(long userId, String message) throws Exception {
        return body(post("/api/v1/users/{u}/messages", userId).contentType(MediaType.APPLICATION_JSON).content(message)).get("id").asLong();
    }

    private long addAttachment(long userId, long messageId, String filename, byte[] content) throws Exception {
        return body(post("/api/v1/users/{u}/messages/{m}/attachments?filename={f}", userId, messageId, filename)
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(content)).get("id").asLong();
    }

    private static List<Long> ids(JsonNode page) {
        List<Long> ids = new ArrayList<>();
        page.get("items").forEach(item -> ids.add(item.get("id").asLong()));
        return ids;
    }

    private static String message(String subject, String text, String clientRef, List<Long> labelIds, Long inReplyTo, Instant receivedAt) {
        return message(subject, text, clientRef, labelIds, inReplyTo, receivedAt, null);
    }

    private static String message(String subject, String text, String clientRef, List<Long> labelIds, Long inReplyTo, Instant receivedAt,
                                  Long folderId) {
        StringBuilder out = new StringBuilder("{\"from\":\"sender@example.org\",\"subject\":\"%s\",\"body\":\"%s\",".formatted(subject, text));
        out.append("\"recipients\":[{\"address\":\"to@example.org\",\"kind\":\"to\"},{\"address\":\"cc@example.org\",\"displayName\":\"Cc\",\"kind\":\"cc\"}],");
        out.append("\"headers\":{\"X-Mailer\":\"test\"},\"labelIds\":").append(labelIds);
        if (clientRef != null) {
            out.append(",\"clientRef\":\"").append(clientRef).append('"');
        }
        if (inReplyTo != null) {
            out.append(",\"inReplyTo\":").append(inReplyTo);
        }
        if (receivedAt != null) {
            out.append(",\"receivedAt\":\"").append(receivedAt).append('"');
        }
        if (folderId != null) {
            out.append(",\"folderId\":").append(folderId);
        }
        return out.append('}').toString();
    }
}
