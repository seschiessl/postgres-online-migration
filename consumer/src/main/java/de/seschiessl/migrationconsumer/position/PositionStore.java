package de.seschiessl.migrationconsumer.position;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The position of the consumer and the transactions it has applied, in the schema {@code migration} of the target (created by the
 * administrators in every run, {@code migration-schema.sql}). Everything is written with the connection of the transaction that
 * applies the changes, so the changes and the position are committed together or not at all (Kafka docs, "Message Delivery
 * Semantics": storing the offset in the same place as the output).
 */
public final class PositionStore {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final String run;

    public PositionStore(String run) {
        this.run = run;
    }

    public Position load(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select transaction_offset, next_offsets::text from migration.apply_state where run = ?")) {
            ps.setString(1, run);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Position.NONE;
                }
                Map<String, Long> offsets = mapper.readValue(rs.getString(2), new TypeReference<Map<String, Long>>() { });
                return new Position(rs.getLong(1), offsets);
            }
        }
    }

    public void save(Connection c, Position position) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                insert into migration.apply_state (run, transaction_offset, next_offsets, updated_at)
                values (?, ?, cast(? as jsonb), now())
                on conflict (run) do update set transaction_offset = excluded.transaction_offset,
                    next_offsets = excluded.next_offsets, updated_at = excluded.updated_at""")) {
            ps.setString(1, run);
            ps.setLong(2, position.transactionOffset());
            ps.setString(3, mapper.writeValueAsString(position.nextOffsets()));
            ps.executeUpdate();
        }
    }

    public boolean isApplied(Connection c, long txId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("select 1 from migration.applied_tx where run = ? and tx_id = ?")) {
            ps.setString(1, run);
            ps.setLong(2, txId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public void markApplied(Connection c, long txId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("insert into migration.applied_tx (run, tx_id) values (?, ?) on conflict do nothing")) {
            ps.setString(1, run);
            ps.setLong(2, txId);
            ps.executeUpdate();
        }
    }

    /** Rows applied per table in the snapshot, and which tables are complete. */
    public record SnapshotRow(long rowsApplied, Long rowsExpected, boolean complete) {
    }

    public Map<String, SnapshotRow> loadSnapshot(Connection c) throws SQLException {
        Map<String, SnapshotRow> result = new java.util.HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("select table_name, rows_applied, rows_expected, complete from migration.snapshot_state where run = ?")) {
            ps.setString(1, run);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long expected = rs.getLong(3);
                    result.put(rs.getString(1), new SnapshotRow(rs.getLong(2), rs.wasNull() ? null : expected, rs.getBoolean(4)));
                }
            }
        }
        return result;
    }

    public void addSnapshotRows(Connection c, String table, long rows) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                insert into migration.snapshot_state (run, table_name, rows_applied) values (?, ?, ?)
                on conflict (run, table_name) do update set rows_applied = migration.snapshot_state.rows_applied + excluded.rows_applied""")) {
            ps.setString(1, run);
            ps.setString(2, table);
            ps.setLong(3, rows);
            ps.executeUpdate();
        }
    }

    public void markSnapshotComplete(Connection c, String table, long expected) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                insert into migration.snapshot_state (run, table_name, rows_applied, rows_expected, complete) values (?, ?, 0, ?, true)
                on conflict (run, table_name) do update set rows_expected = excluded.rows_expected, complete = true""")) {
            ps.setString(1, run);
            ps.setString(2, table);
            ps.setLong(3, expected);
            ps.executeUpdate();
        }
    }
}
