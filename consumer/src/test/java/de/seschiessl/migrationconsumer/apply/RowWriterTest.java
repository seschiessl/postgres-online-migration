package de.seschiessl.migrationconsumer.apply;

import static de.seschiessl.migrationconsumer.apply.Events.create;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RowWriterTest {

    private DataSource ds;
    private RowWriter writer;

    @BeforeEach
    void setUp() throws Exception {
        TargetDatabase.reset();
        ds = TargetDatabase.dataSource();
        writer = new RowWriter(Catalog.load(ds, List.of("public"), List.of("public.flyway_schema_history")), new StatementBuilder());
    }

    private static String user(int id) {
        return "{\"id\": " + id + ", \"username\": \"user" + id + "\", \"display_name\": \"User " + id + "\", \"created_at\": \"2026-11-24T10:00:00Z\"}";
    }

    private static String mailbox(int userId) {
        return "{\"user_id\": " + userId + ", \"address\": \"u" + userId + "@example.org\", \"quota_bytes\": 1, \"used_bytes\": 0, \"message_count\": 0, \"unread_count\": 0}";
    }

    @Test
    void writesManyRowsOfSeveralTablesInBatchesAndKeepsTheirOrder() throws Exception {
        List<ChangeEvent> events = new ArrayList<>();
        for (int i = 1; i <= 1200; i++) {
            events.add(create("app_user", 1, 0, user(i)));
        }
        for (int i = 1; i <= 1200; i++) {
            events.add(create("mailbox", 1, 0, mailbox(i))); // needs the user above: the order matters
        }
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            writer.writeAll(c, events, 500);
            c.commit();
        }
        assertThat(query("select count(*) from app_user")).isEqualTo("1200");
        assertThat(query("select count(*) from mailbox")).isEqualTo("1200");
    }

    @Test
    void aRowThatViolatesAForeignKeyStopsTheBatchWithItsSqlState() throws Exception {
        List<ChangeEvent> events = List.of(create("app_user", 1, 0, user(1)), create("mailbox", 1, 0, mailbox(1)), create("mailbox", 1, 0, mailbox(99)));
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            assertThatThrownBy(() -> writer.writeAll(c, events, 500))
                    .isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23503"));
            c.rollback();
        }
        assertThat(query("select count(*) from app_user")).isEqualTo("0");
    }

    private String query(String sql) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
