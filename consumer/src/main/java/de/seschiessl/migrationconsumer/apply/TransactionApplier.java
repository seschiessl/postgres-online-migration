package de.seschiessl.migrationconsumer.apply;

import de.seschiessl.migrationconsumer.catalog.Catalog;
import de.seschiessl.migrationconsumer.position.Position;
import de.seschiessl.migrationconsumer.position.PositionStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies one transaction of the source as one transaction of the target, together with the position of the consumer (section 1 and
 * 3 of docs/i3-design.md of tool-migration).
 *
 * <p>In {@link Mode#STRICT} the target is the state of the source before the transaction, so every foreign key is satisfied when it
 * is checked and nothing waits or is retried in the hope that it resolves itself. Only errors that say "try again" (deadlock,
 * serialization failure, a lost connection, an expired token, too many connections) repeat the whole transaction after a pause;
 * everything else ends with an {@link ApplyException}. In {@link Mode#TOLERANT} an event that violates a constraint is skipped and
 * counted. In {@link Mode#TARGET_LEADS} an event of a row that the application has written on the target is skipped as well.
 */
public final class TransactionApplier {

    private static final Logger log = LoggerFactory.getLogger(TransactionApplier.class);

    private final DataSource dataSource;
    private final RowWriter writer;
    private final PositionStore positions;
    private final int maxAttempts;
    private final long pauseMillis;

    public TransactionApplier(DataSource dataSource, Catalog catalog, StatementBuilder statements, PositionStore positions,
                              int maxAttempts, long pauseMillis) {
        this.dataSource = dataSource;
        this.writer = new RowWriter(catalog, statements);
        this.positions = positions;
        this.maxAttempts = maxAttempts;
        this.pauseMillis = pauseMillis;
    }

    public ApplyResult apply(SourceTransaction tx, Mode mode, Position position) {
        return apply(tx, mode, position, List.of());
    }

    /**
     * Applies the transaction and records the rows of {@code migration.marker} that it contains in {@code migration.marker} of the target,
     * in the same transaction, with the time of their arrival (the replication lag of the run, measured the same way in every iteration).
     */
    public ApplyResult apply(SourceTransaction tx, Mode mode, Position position, List<StreamReader.MarkerEvent> markers) {
        for (int attempt = 1; ; attempt++) {
            try {
                return applyOnce(tx, mode, position, markers, attempt);
            } catch (SQLException e) {
                if (isRetriable(e) && attempt < maxAttempts) {
                    log.warn("Transaction {} of the source: attempt {} failed ({}, SQLSTATE {}), trying again", tx.txId(), attempt, e.getMessage(), e.getSQLState());
                    pause(pauseMillis * attempt);
                    continue;
                }
                throw new ApplyException(tx.txId(), e.getSQLState(), e.getMessage(), e);
            } catch (RowWriter.MissingRowException e) {
                throw new ApplyException(tx.txId(), null, e.getMessage(), e);
            }
        }
    }

    private ApplyResult applyOnce(SourceTransaction tx, Mode mode, Position position, List<StreamReader.MarkerEvent> markers, int attempt)
            throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                if (positions.isApplied(c, tx.txId())) {
                    c.rollback();
                    return ApplyResult.already();
                }
                int applied = 0;
                int conflicts = 0;
                int missing = 0;
                int targetWrites = 0;
                for (ChangeEvent event : tx.events()) {
                    if (mode == Mode.STRICT) {
                        writer.write(c, event);
                        applied++;
                        continue;
                    }
                    if (mode == Mode.TARGET_LEADS && writer.writtenOnTarget(c, event)) {
                        targetWrites++;
                        continue;
                    }
                    Savepoint savepoint = c.setSavepoint();
                    try {
                        writer.write(c, event);
                        applied++;
                    } catch (SQLException e) {
                        if (!isIntegrityViolation(e)) {
                            throw e;
                        }
                        c.rollback(savepoint);
                        conflicts++;
                        log.info("Transaction {}: {} of {} skipped, it violates a constraint ({})", tx.txId(), event.op(), event.tableId(), e.getMessage());
                    } catch (RowWriter.MissingRowException e) {
                        c.rollback(savepoint);
                        missing++;
                        log.info("Transaction {}: {}", tx.txId(), e.getMessage());
                    }
                }
                recordMarkers(c, markers);
                positions.save(c, position);
                positions.markApplied(c, tx.txId());
                c.commit();
                return new ApplyResult(applied, conflicts, missing, targetWrites, attempt, false);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** A marker that Debezium sends again after a crash keeps the time of its first arrival. */
    private static void recordMarkers(Connection c, List<StreamReader.MarkerEvent> markers) throws SQLException {
        if (markers.isEmpty()) {
            return;
        }
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO migration.marker (id, name, created_at) VALUES (?, ?, ?::timestamptz) ON CONFLICT (id) DO NOTHING")) {
            for (StreamReader.MarkerEvent m : markers) {
                if (m.id() == null || m.createdAt() == null) {
                    continue;
                }
                insert.setLong(1, m.id());
                insert.setString(2, m.name());
                insert.setString(3, m.createdAt());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** Class 23: integrity constraint violation. Foreign key (23503) and unique (23505) are what two writers or an overlap cause. */
    static boolean isIntegrityViolation(SQLException e) {
        return "23503".equals(e.getSQLState()) || "23505".equals(e.getSQLState());
    }

    /**
     * Errors that say "try again": serialization failure, deadlock, class 08 (connection), administrator shutdown (a restart of the
     * server), too many connections.
     */
    static boolean isRetriable(SQLException e) {
        String state = e.getSQLState();
        return state != null && (state.equals("40001") || state.equals("40P01") || state.startsWith("08") || state.equals("57P01") || state.equals("53300"));
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to try a transaction again", e);
        }
    }
}
