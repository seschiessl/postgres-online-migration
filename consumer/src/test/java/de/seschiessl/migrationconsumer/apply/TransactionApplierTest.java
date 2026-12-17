package de.seschiessl.migrationconsumer.apply;

import static de.seschiessl.migrationconsumer.apply.Events.FOLDER_1;
import static de.seschiessl.migrationconsumer.apply.Events.MAILBOX_1;
import static de.seschiessl.migrationconsumer.apply.Events.USER_1;
import static de.seschiessl.migrationconsumer.apply.Events.create;
import static de.seschiessl.migrationconsumer.apply.Events.delete;
import static de.seschiessl.migrationconsumer.apply.Events.tx;
import static de.seschiessl.migrationconsumer.apply.Events.update;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.Position;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The applier against a real PostgreSQL 18 with the schema of the mailbox service. */
class TransactionApplierTest {

    private static final Position POSITION = new Position(7, Map.of("mb.public.mailbox-0", 12L));

    private DataSource ds;
    private TransactionApplier applier;
    private PositionStore positions;

    @BeforeEach
    void setUp() throws Exception {
        TargetDatabase.reset();
        ds = TargetDatabase.dataSource();
        positions = new PositionStore("run-1");
        Catalog catalog = Catalog.load(ds, List.of("public"), List.of("public.flyway_schema_history"));
        applier = new TransactionApplier(ds, catalog, new StatementBuilder(), positions, 3, 10);
    }

    @Test
    void appliesAWholeTransactionWithForeignKeysAndIdentityColumns() throws Exception {
        ApplyResult result = applier.apply(tx(100,
                create("app_user", 100, 1, USER_1),
                create("mailbox", 100, 2, MAILBOX_1),
                create("folder", 100, 3, FOLDER_1)), Mode.STRICT, POSITION);

        assertThat(result.applied()).isEqualTo(3);
        assertThat(result.alreadyApplied()).isFalse();
        // The id of the source is kept although the column is GENERATED ALWAYS (OVERRIDING SYSTEM VALUE), the citext keeps its case.
        assertThat(query("select id || '/' || username || '/' || display_name from app_user")).isEqualTo("1/Ann/Ann Example");
        assertThat(query("select to_char(created_at at time zone 'UTC', 'YYYY-MM-DD HH24:MI:SS.US') from app_user")).isEqualTo("2026-11-24 10:00:00.123456");
        assertThat(query("select count(*) from folder")).isEqualTo("1");
        // The position is stored in the same transaction.
        try (Connection c = ds.getConnection()) {
            assertThat(positions.load(c)).isEqualTo(POSITION);
            assertThat(positions.isApplied(c, 100)).isTrue();
        }
    }

    @Test
    void updatesAndDeletesWithCascade() throws Exception {
        applier.apply(tx(100, create("app_user", 100, 1, USER_1), create("mailbox", 100, 2, MAILBOX_1), create("folder", 100, 3, FOLDER_1)), Mode.STRICT, POSITION);

        applier.apply(tx(101, update("mailbox", 101, 1, MAILBOX_1.replace("\"used_bytes\": 0", "\"used_bytes\": 500"))), Mode.STRICT, POSITION);
        assertThat(query("select used_bytes from mailbox")).isEqualTo("500");

        // The source deletes the user and writes the deletes of the cascade as well: the target cascades by itself, so the
        // events of the child rows find nothing left to delete, which is no error.
        ApplyResult result = applier.apply(tx(102,
                delete("app_user", 102, 1, "{\"id\": 1}"),
                delete("mailbox", 102, 2, "{\"user_id\": 1}"),
                delete("folder", 102, 3, "{\"id\": 1}")), Mode.STRICT, POSITION);
        assertThat(result.applied()).isEqualTo(3);
        assertThat(query("select (select count(*) from app_user) + (select count(*) from mailbox) + (select count(*) from folder)")).isEqualTo("0");
    }

    @Test
    void aTransactionThatIsSentAgainIsSkipped() throws Exception {
        SourceTransaction t = tx(100, create("app_user", 100, 1, USER_1));
        applier.apply(t, Mode.STRICT, POSITION);
        applier.apply(tx(101, update("app_user", 101, 1, USER_1.replace("Ann Example", "Ann Changed"))), Mode.STRICT, POSITION);

        // Debezium sends transaction 100 again after a crash: it must not overwrite the newer state with the older one.
        ApplyResult again = applier.apply(t, Mode.STRICT, POSITION);

        assertThat(again.alreadyApplied()).isTrue();
        assertThat(query("select display_name from app_user")).isEqualTo("Ann Changed");
    }

    @Test
    void strictModeIsAllOrNothing() throws Exception {
        SourceTransaction broken = tx(100,
                create("app_user", 100, 1, USER_1),
                create("mailbox", 100, 2, MAILBOX_1.replace("\"user_id\": 1", "\"user_id\": 999")));

        assertThatThrownBy(() -> applier.apply(broken, Mode.STRICT, POSITION))
                .isInstanceOf(ApplyException.class)
                .hasMessageContaining("Transaction 100")
                .satisfies(e -> assertThat(((ApplyException) e).sqlState()).isEqualTo("23503"));

        assertThat(query("select count(*) from app_user")).isEqualTo("0");
        try (Connection c = ds.getConnection()) {
            assertThat(positions.load(c)).isEqualTo(Position.NONE);
            assertThat(positions.isApplied(c, 100)).isFalse();
        }
    }

    @Test
    void tolerantModeSkipsWhatViolatesAConstraintAndKeepsTheRest() throws Exception {
        SourceTransaction t = tx(100,
                create("app_user", 100, 1, USER_1),
                create("mailbox", 100, 2, MAILBOX_1.replace("\"user_id\": 1", "\"user_id\": 999")),
                create("folder", 100, 3, FOLDER_1));

        ApplyResult result = applier.apply(t, Mode.TOLERANT, POSITION);

        // the folder references mailbox 1, which does not exist either: it is skipped as well
        assertThat(result.applied()).isEqualTo(1);
        assertThat(result.skippedConflicts()).isEqualTo(2);
        assertThat(query("select count(*) from app_user")).isEqualTo("1");
        try (Connection c = ds.getConnection()) {
            assertThat(positions.isApplied(c, 100)).isTrue();
        }
    }

    @Test
    void anUnchangedLargeValueIsNotWrittenOver() throws Exception {
        applier.apply(tx(100, create("app_user", 100, 1, USER_1), create("mailbox", 100, 2, MAILBOX_1), create("folder", 100, 3, FOLDER_1),
                create("message", 100, 4, message("old body", false))), Mode.STRICT, POSITION);

        // An update that does not carry the body (TOAST): Debezium sends a placeholder in its place.
        String update = message(ValueBinderPlaceholder.TEXT, true);
        applier.apply(tx(101, update("message", 101, 1, update)), Mode.STRICT, POSITION);

        assertThat(query("select body || '/' || is_read from message")).isEqualTo("old body/true");
    }

    @Test
    void anUpdateWithAPlaceholderForAMissingRowFailsInStrictModeAndIsCountedInTolerantMode() throws Exception {
        String update = message(ValueBinderPlaceholder.TEXT, true);

        assertThatThrownBy(() -> applier.apply(tx(101, update("message", 101, 1, update)), Mode.STRICT, POSITION))
                .isInstanceOf(ApplyException.class).hasMessageContaining("not on the target");

        ApplyResult result = applier.apply(tx(102, update("message", 102, 1, update)), Mode.TOLERANT, POSITION);
        assertThat(result.skippedMissing()).isEqualTo(1);
        assertThat(result.applied()).isZero();
    }

    @Test
    void typesArriveAsDebeziumWritesThem() throws Exception {
        byte[] content = {0, 1, 2, (byte) 255, 42};
        String attachment = """
                {"id": 5, "message_id": 10, "filename": "a.bin", "content_type": "application/octet-stream", "size_bytes": 5, "content": "%s"}"""
                .formatted(Base64.getEncoder().encodeToString(content));
        String recipient = """
                {"id": 6, "message_id": 10, "address": "Bob@Example.org", "display_name": null, "kind": "cc"}""";
        applier.apply(tx(100, create("app_user", 100, 1, USER_1), create("mailbox", 100, 2, MAILBOX_1), create("folder", 100, 3, FOLDER_1),
                create("message", 100, 4, message("body", false)), create("attachment", 100, 5, attachment),
                create("message_recipient", 100, 6, recipient)), Mode.STRICT, POSITION);

        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            ResultSet rs = s.executeQuery("select content from attachment");
            rs.next();
            assertThat(rs.getBytes(1)).isEqualTo(content);
        }
        assertThat(query("select headers ->> 'a' from message")).isEqualTo("1");   // jsonb arrives as a string
        assertThat(query("select kind::text from message_recipient")).isEqualTo("cc"); // enum
        assertThat(query("select count(*) from message_recipient where address = 'bob@example.org'")).isEqualTo("1"); // citext
    }

    @Test
    void aLinkTableThatConsistsOfItsKeyOnlyIsWrittenOnce() throws Exception {
        String label = "{\"id\": 3, \"user_id\": 1, \"name\": \"work\", \"color\": null}";
        SourceTransaction t = tx(100, create("app_user", 100, 1, USER_1), create("mailbox", 100, 2, MAILBOX_1), create("folder", 100, 3, FOLDER_1),
                create("message", 100, 4, message("body", false)), create("label", 100, 5, label),
                create("message_label", 100, 6, "{\"message_id\": 10, \"label_id\": 3}"));
        applier.apply(t, Mode.STRICT, POSITION);

        // the same row again in another transaction (a replay of the snapshot): DO NOTHING, no error
        applier.apply(tx(101, create("message_label", 101, 1, "{\"message_id\": 10, \"label_id\": 3}")), Mode.STRICT, POSITION);

        assertThat(query("select count(*) from message_label")).isEqualTo("1");
    }

    @Test
    void theTriggerRecordsTheRowsOfTheApplicationAndNotThoseOfTheConsumer() throws Exception {
        applier.apply(tx(100, create("app_user", 100, 1, USER_1)), Mode.STRICT, POSITION);
        install("app_user", "someone-else");
        execute("insert into app_user (id, username, display_name) overriding system value values (10, 'Bob', 'Bob'), (11, 'Cy', 'Cy')");
        execute("update app_user set display_name = 'Robert' where username = 'Bob'");
        // the same session, named as the session user of the consumer: nothing is recorded
        install("mailbox", query("select session_user"));
        execute("insert into mailbox (user_id, address) values (1, 'ann@example.org')");

        assertThat(query("select count(*) from migration.target_writes where table_name = 'public.app_user'")).isEqualTo("2");
        assertThat(query("select count(*) from migration.target_writes where table_name = 'public.mailbox'")).isEqualTo("0");
        // the key is the object {column: value}, the way the consumer looks for it
        assertThat(query("select min((pk ->> 'id')::int) from migration.target_writes where table_name = 'public.app_user'")).isEqualTo("10");
    }

    @Test
    void afterTheFlipTheTargetWinsAndTheRestOfALateTransactionIsApplied() throws Exception {
        applier.apply(tx(100, create("app_user", 100, 1, USER_1), create("mailbox", 100, 2, MAILBOX_1), create("folder", 100, 3, FOLDER_1)),
                Mode.STRICT, POSITION);
        install("mailbox", "the-consumer");
        install("folder", "the-consumer");
        // the application writes the mailbox on the target after the flip
        execute("update mailbox set used_bytes = 900, message_count = 9 where user_id = 1");
        execute("update folder set name = 'Written on the target' where id = 1");

        // a late transaction of the source: an older state of the mailbox, a changed folder name, and a new user
        ApplyResult result = applier.apply(tx(101,
                update("mailbox", 101, 1, MAILBOX_1.replace("\"used_bytes\": 0", "\"used_bytes\": 500")),
                update("folder", 101, 2, FOLDER_1.replace("\"name\": \"Inbox\"", "\"name\": \"Old\"")),
                create("app_user", 101, 3, USER_1.replace("\"id\": 1", "\"id\": 2").replace("Ann", "Zed"))), Mode.TARGET_LEADS, POSITION);

        assertThat(result.skippedTargetWrites()).isEqualTo(2);
        assertThat(result.applied()).isEqualTo(1);
        assertThat(query("select used_bytes || '/' || message_count from mailbox")).isEqualTo("900/9");
        assertThat(query("select name from folder")).isEqualTo("Written on the target");
        assertThat(query("select count(*) from app_user where id = 2")).isEqualTo("1");
    }

    @Test
    void afterTheFlipWhatViolatesAConstraintIsSkippedAndCounted() throws Exception {
        applier.apply(tx(100, create("app_user", 100, 1, USER_1)), Mode.STRICT, POSITION);
        // the application has deleted the user on the target, so the late mailbox of the source has no parent: no row in target_writes
        // for the mailbox, a violation of the foreign key
        ApplyResult result = applier.apply(tx(101, create("mailbox", 101, 1, MAILBOX_1.replace("\"user_id\": 1", "\"user_id\": 777"))),
                Mode.TARGET_LEADS, POSITION);

        assertThat(result.skippedConflicts()).isEqualTo(1);
        assertThat(result.skippedTargetWrites()).isZero();
    }

    /** The trigger of the run of iteration 3b on a table, with the key columns of the table. */
    private void install(String table, String consumerSessionUser) throws SQLException {
        String keys = query("select string_agg(quote_literal(a.attname), ', ' order by array_position(i.indkey::int[], a.attnum::int)) "
                + "from pg_index i join pg_attribute a on a.attrelid = i.indrelid and a.attnum = any(i.indkey) "
                + "where i.indrelid = 'public." + table + "'::regclass and i.indisprimary");
        execute("create or replace trigger target_writes after insert or update or delete on public." + table
                + " for each row execute function migration.record_target_write(" + "'" + consumerSessionUser.replace("'", "''") + "', " + keys + ")");
    }

    private void execute(String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    @Test
    void classifiesTheErrorsThatAreTriedAgain() {
        assertThat(TransactionApplier.isRetriable(new SQLException("deadlock", "40P01"))).isTrue();
        assertThat(TransactionApplier.isRetriable(new SQLException("serialization", "40001"))).isTrue();
        assertThat(TransactionApplier.isRetriable(new SQLException("connection", "08006"))).isTrue();
        assertThat(TransactionApplier.isRetriable(new SQLException("shutdown", "57P01"))).isTrue();
        assertThat(TransactionApplier.isRetriable(new SQLException("too many", "53300"))).isTrue();
        assertThat(TransactionApplier.isRetriable(new SQLException("foreign key", "23503"))).isFalse();
        assertThat(TransactionApplier.isRetriable(new SQLException("syntax", "42601"))).isFalse();
    }

    private static String message(String body, boolean read) {
        return """
                {"id": 10, "user_id": 1, "folder_id": 1, "in_reply_to": null, "sender": "ann@example.org", "subject": "Hello",
                 "snippet": null, "body": "%s", "headers": "{\\"a\\": 1}", "received_at": "2026-11-24T10:00:00Z",
                 "is_read": %s, "is_starred": false, "has_attachments": false, "size_bytes": 10, "client_ref": null}"""
                .formatted(body, read);
    }

    private String query(String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    /** The placeholder of Debezium (kept apart so that the test reads what it means). */
    private static final class ValueBinderPlaceholder {
        static final String TEXT = de.seschiessl.migrationconsumer.catalog.ValueBinder.UNAVAILABLE;
    }
}
