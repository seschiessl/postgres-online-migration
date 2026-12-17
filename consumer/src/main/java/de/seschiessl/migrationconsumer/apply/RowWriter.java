package de.seschiessl.migrationconsumer.apply;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.catalog.ColumnInfo;
import de.seschiessl.migrationconsumer.catalog.TableInfo;
import de.seschiessl.migrationconsumer.catalog.ValueBinder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Writes change events of rows to the target, with the connection of the caller (who owns the transaction). */
public final class RowWriter {

    /** An update with an unchanged large value for a row that is not on the target. */
    public static final class MissingRowException extends RuntimeException {
        MissingRowException(String message) {
            super(message);
        }
    }

    /**
     * What an event turns into: the statement and the values for its parameters.
     *
     * @param expectRow an UPDATE of the columns that did arrive (the event carries unchanged large values): it has to change exactly one row
     */
    private record Plan(StatementBuilder.Prepared statement, Map<String, JsonNode> values, boolean expectRow, ChangeEvent event, TableInfo table) {
    }

    private final Catalog catalog;
    private final StatementBuilder statements;

    public RowWriter(Catalog catalog, StatementBuilder statements) {
        this.catalog = catalog;
        this.statements = statements;
    }

    /** One event, one statement. */
    public void write(Connection c, ChangeEvent event) throws SQLException {
        Plan plan = plan(event);
        if (plan == null) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(plan.statement().sql())) {
            bind(ps, plan);
            int rows = ps.executeUpdate();
            if (plan.expectRow() && rows == 0) {
                throw missing(plan);
            }
        }
    }

    /** Whether the application has written the row of the event on the target (a row of {@code migration.target_writes}). */
    public boolean writtenOnTarget(Connection c, ChangeEvent event) throws SQLException {
        TableInfo table = catalog.table(event.schema(), event.table());
        Map<String, JsonNode> key = event.op() == Op.DELETE ? event.before() : event.after();
        StatementBuilder.Prepared prepared = statements.targetWrite(table);
        try (PreparedStatement ps = c.prepareStatement(prepared.sql())) {
            ps.setString(1, table.id());
            int index = 2;
            for (ColumnInfo column : prepared.parameters()) {
                JsonNode value = key.get(column.name());
                if (value == null) {
                    throw new IllegalStateException("The event for " + event.tableId() + " has no value for the key column " + column.name());
                }
                ValueBinder.bind(ps, index++, column, value);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    /**
     * Many events in the order given, as JDBC batches: consecutive events with the same statement (the rows of a table in the snapshot) share one
     * prepared statement and go to the server together, which is what makes the snapshot fast (one round trip per batch, not per row). An
     * error (a foreign key that is not satisfied yet) stops the batch with an {@link SQLException}; the caller decides what to do with the transaction.
     */
    public void writeAll(Connection c, List<ChangeEvent> events, int batchSize) throws SQLException {
        PreparedStatement open = null;
        String openSql = null;
        int inBatch = 0;
        try {
            for (ChangeEvent event : events) {
                Plan plan = plan(event);
                if (plan == null) {
                    continue;
                }
                if (plan.expectRow()) { // needs its own result: not batched
                    open = flushAndClose(open);
                    openSql = null;
                    inBatch = 0;
                    write(c, event);
                    continue;
                }
                if (open == null || !plan.statement().sql().equals(openSql) || inBatch >= batchSize) {
                    open = flushAndClose(open);
                    open = c.prepareStatement(plan.statement().sql());
                    openSql = plan.statement().sql();
                    inBatch = 0;
                }
                bind(open, plan);
                open.addBatch();
                inBatch++;
            }
            open = flushAndClose(open);
        } finally {
            if (open != null) {
                try {
                    open.close();
                } catch (SQLException ignored) {
                    // the first error is the one that matters
                }
            }
        }
    }

    private static PreparedStatement flushAndClose(PreparedStatement ps) throws SQLException {
        if (ps != null) {
            try {
                ps.executeBatch();
            } finally {
                ps.close();
            }
        }
        return null;
    }

    private Plan plan(ChangeEvent event) {
        TableInfo table = catalog.table(event.schema(), event.table());
        if (event.op() == Op.DELETE) {
            return new Plan(statements.delete(table), event.before(), false, event, table);
        }
        Map<String, JsonNode> after = event.after();
        List<ColumnInfo> written = new ArrayList<>();
        List<ColumnInfo> unavailable = new ArrayList<>();
        for (String name : after.keySet()) {
            ColumnInfo column = table.column(name).orElseThrow(() ->
                    new IllegalStateException("The column " + table.id() + "." + name + " of the event does not exist on the target"));
            if (column.generated()) {
                continue;
            }
            (ValueBinder.isUnavailable(after.get(name)) ? unavailable : written).add(column);
        }
        for (String key : table.keyColumns()) {
            if (!after.containsKey(key)) {
                throw new IllegalStateException("The event for " + table.id() + " has no value for the key column " + key);
            }
        }
        if (unavailable.isEmpty()) {
            return new Plan(statements.upsert(table, written), after, false, event, table);
        }
        // An unchanged large value (TOAST) is not in the event: writing the placeholder would put its text into the column.
        // The row must exist, so this is an UPDATE of the columns that did arrive.
        List<ColumnInfo> setColumns = written.stream().filter(col -> !table.keyColumns().contains(col.name())).toList();
        if (setColumns.isEmpty()) {
            return null; // nothing changed that matters (only the key and unchanged values)
        }
        return new Plan(statements.update(table, setColumns), after, true, event, table);
    }

    private static void bind(PreparedStatement ps, Plan plan) throws SQLException {
        int index = 1;
        for (ColumnInfo column : plan.statement().parameters()) {
            JsonNode value = plan.values().get(column.name());
            if (value == null) {
                throw new IllegalStateException("The event for " + plan.event().tableId() + " has no value for the column " + column.name());
            }
            ValueBinder.bind(ps, index++, column, value);
        }
    }

    private static MissingRowException missing(Plan plan) {
        String key = plan.table().keyColumns().stream().map(k -> k + "=" + plan.values().get(k)).toList().toString();
        return new MissingRowException("Update of " + plan.table().id() + " " + key + " carries unchanged large values but the row is not on the target");
    }
}
