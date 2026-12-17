package de.seschiessl.migrationconsumer.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CatalogTest {

    private DataSource ds;

    @BeforeEach
    void setUp() throws Exception {
        de.seschiessl.migrationconsumer.apply.TargetDatabase.reset();
        ds = de.seschiessl.migrationconsumer.apply.TargetDatabase.dataSource();
    }

    @Test
    void readsColumnsKeysAndTheOrderOfTheForeignKeys() throws Exception {
        Catalog catalog = Catalog.load(ds, List.of("public"), List.of("public.flyway_schema_history"));

        List<String> order = catalog.loadOrder();
        assertThat(order).containsExactlyInAnyOrder("public.app_user", "public.mailbox", "public.folder", "public.label", "public.message",
                "public.message_recipient", "public.message_label", "public.attachment");
        // parents before their children
        assertThat(order.indexOf("public.app_user")).isLessThan(order.indexOf("public.mailbox"));
        assertThat(order.indexOf("public.mailbox")).isLessThan(order.indexOf("public.folder"));
        assertThat(order.indexOf("public.folder")).isLessThan(order.indexOf("public.message"));
        assertThat(order.indexOf("public.label")).isLessThan(order.indexOf("public.message_label"));
        assertThat(order.indexOf("public.message")).isLessThan(order.indexOf("public.attachment"));

        TableInfo messageLabel = catalog.table("public", "message_label");
        assertThat(messageLabel.keyColumns()).containsExactly("message_id", "label_id");
        TableInfo user = catalog.table("public", "app_user");
        assertThat(user.column("id").orElseThrow().identity()).isTrue();
        assertThat(user.column("username").orElseThrow().type()).isEqualTo("citext");
        assertThat(user.column("created_at").orElseThrow().type()).isEqualTo("timestamp with time zone");
        assertThat(catalog.unsupportedColumns()).isEmpty();
    }

    @Test
    void namesTheColumnsWhoseTypeNeedsTheSchemaOfTheMessage() throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("create table public.price (id bigint primary key, amount numeric(10,2), day date, at timestamp, ok text)");
        }
        List<String> problems = Catalog.load(ds, List.of("public"), List.of()).unsupportedColumns();

        assertThat(problems).anyMatch(p -> p.startsWith("public.price.amount")).anyMatch(p -> p.startsWith("public.price.day"))
                .anyMatch(p -> p.startsWith("public.price.at")).noneMatch(p -> p.startsWith("public.price.ok"));
    }

    @Test
    void refusesATableWithoutAPrimaryKey() throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("create table public.nokey (a int)");
        }
        assertThatThrownBy(() -> Catalog.load(ds, List.of("public"), List.of()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("public.nokey").hasMessageContaining("no primary key");
    }

    @Test
    void aCycleBetweenTablesHasNoOrder() {
        Map<String, Set<String>> parents = Map.of("public.a", Set.of("public.b"), "public.b", Set.of("public.a"));
        assertThatThrownBy(() -> Catalog.topologicalOrder(parents)).isInstanceOf(IllegalStateException.class).hasMessageContaining("cycle");
    }
}
