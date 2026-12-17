package de.seschiessl.migrationconsumer.apply;

import de.seschiessl.migrationconsumer.catalog.ColumnInfo;
import de.seschiessl.migrationconsumer.catalog.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Generates the statements per table from the catalog of the target, and caches them. */
public final class StatementBuilder {

    /** A statement and the columns of its parameters, in order. */
    public record Prepared(String sql, List<ColumnInfo> parameters) {
    }

    private final Map<String, Prepared> cache = new ConcurrentHashMap<>();

    /**
     * {@code INSERT ... OVERRIDING SYSTEM VALUE ... ON CONFLICT (key) DO UPDATE SET <all columns but the key> = EXCLUDED.<column>}.
     * OVERRIDING SYSTEM VALUE is needed for the GENERATED ALWAYS identity columns; the key is not in the SET list because an
     * identity column cannot be updated. A table that consists of its key only (a link table) gets DO NOTHING.
     */
    public Prepared upsert(TableInfo table, List<ColumnInfo> columns) {
        return cache.computeIfAbsent("upsert|" + table.id() + "|" + names(columns), k -> {
            List<String> names = columns.stream().map(c -> TableInfo.quote(c.name())).toList();
            String values = String.join(", ", columns.stream().map(c -> "CAST(? AS " + c.type() + ")").toList());
            List<String> sets = columns.stream().filter(c -> !table.keyColumns().contains(c.name()))
                    .map(c -> TableInfo.quote(c.name()) + " = EXCLUDED." + TableInfo.quote(c.name())).toList();
            String conflict = sets.isEmpty() ? "DO NOTHING" : "DO UPDATE SET " + String.join(", ", sets);
            String sql = "INSERT INTO " + table.qualifiedName() + " (" + String.join(", ", names) + ") OVERRIDING SYSTEM VALUE VALUES (" + values
                    + ") ON CONFLICT (" + String.join(", ", table.keyColumns().stream().map(TableInfo::quote).toList()) + ") " + conflict;
            return new Prepared(sql, columns);
        });
    }

    /** {@code UPDATE ... SET <columns> WHERE <key>}: for an update that does not carry every column (unchanged large values). */
    public Prepared update(TableInfo table, List<ColumnInfo> setColumns) {
        return cache.computeIfAbsent("update|" + table.id() + "|" + names(setColumns), k -> {
            List<ColumnInfo> parameters = new ArrayList<>(setColumns);
            List<String> sets = setColumns.stream().map(c -> TableInfo.quote(c.name()) + " = CAST(? AS " + c.type() + ")").toList();
            String where = whereKey(table, parameters);
            return new Prepared("UPDATE " + table.qualifiedName() + " SET " + String.join(", ", sets) + " WHERE " + where, parameters);
        });
    }

    /** {@code DELETE ... WHERE <key>}. */
    public Prepared delete(TableInfo table) {
        return cache.computeIfAbsent("delete|" + table.id(), k -> {
            List<ColumnInfo> parameters = new ArrayList<>();
            String where = whereKey(table, parameters);
            return new Prepared("DELETE FROM " + table.qualifiedName() + " WHERE " + where, parameters);
        });
    }

    /**
     * Whether the application has written the row on the target: {@code SELECT EXISTS (...)} on {@code migration.target_writes}. The first
     * parameter is the table ({@code schema.name}, as the trigger writes it), then the key columns. The key is compared as jsonb, built
     * the way the trigger builds it ({@code to_jsonb} of the row, so the same text for the same value).
     */
    public Prepared targetWrite(TableInfo table) {
        return cache.computeIfAbsent("targetWrite|" + table.id(), k -> {
            List<ColumnInfo> parameters = new ArrayList<>();
            List<String> pairs = new ArrayList<>();
            for (String key : table.keyColumns()) {
                ColumnInfo column = table.column(key).orElseThrow();
                pairs.add("'" + key.replace("'", "''") + "', CAST(? AS " + column.type() + ")");
                parameters.add(column);
            }
            String sql = "SELECT EXISTS (SELECT 1 FROM migration.target_writes WHERE table_name = ? AND pk = jsonb_build_object("
                    + String.join(", ", pairs) + "))";
            return new Prepared(sql, parameters);
        });
    }

    private static String whereKey(TableInfo table, List<ColumnInfo> parameters) {
        List<String> conditions = new ArrayList<>();
        for (String key : table.keyColumns()) {
            ColumnInfo column = table.column(key).orElseThrow();
            conditions.add(TableInfo.quote(key) + " = CAST(? AS " + column.type() + ")");
            parameters.add(column);
        }
        return String.join(" AND ", conditions);
    }

    private static String names(List<ColumnInfo> columns) {
        return String.join(",", columns.stream().map(ColumnInfo::name).toList());
    }
}
