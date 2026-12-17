package de.seschiessl.administration.consistency;

import de.seschiessl.administration.api.model.ConsistencyCheck;
import de.seschiessl.administration.api.model.ConsistencyCheckRequest;
import de.seschiessl.administration.api.model.TableConsistency;
import de.seschiessl.administration.db.Databases;
import de.seschiessl.administration.db.Databases.Handle;
import de.seschiessl.administration.db.Errors.BadRequestException;
import de.seschiessl.administration.db.Errors.ConflictException;
import de.seschiessl.administration.db.Errors.NotFoundException;
import de.seschiessl.administration.db.Tables;
import de.seschiessl.administration.run.Busy;
import jakarta.annotation.PreDestroy;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Compares two databases table by table after a migration (K1, K2, K4 and K5 of the thesis): the number of rows, a checksum of the
 * content, the primary keys that are missing or additional, the foreign keys that are violated and the sequences that are behind.
 *
 * <p>The checksum is made of chunks of consecutive keys (an md5 of the md5 of every row in key order), so a table of ten gigabytes
 * is read once on each side and, if it differs, the chunks that differ are narrowed down to keys.
 *
 * <p>Each database is read in one snapshot ({@code REPEATABLE READ}, read only), so that a target that is still written (after a
 * migration without a write freeze) is compared as it was at one moment. With {@code excludeTargetWrites} the rows that the
 * application wrote on the target (the keys in {@code migration.target_writes}, read in the same snapshot) are left out on both sides.
 * With {@code targetSnapshot} the target is read in a snapshot that the migration procedure exported at the end of the migration
 * ({@code SET TRANSACTION SNAPSHOT}), so that what the application writes afterwards is not seen at all.
 */
@Service
public class ConsistencyService {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyService.class);

    /** The primary key of every table, in the order of its columns. */
    static final Map<String, List<String>> KEYS = Map.of(
            "app_user", List.of("id"),
            "mailbox", List.of("user_id"),
            "folder", List.of("id"),
            "label", List.of("id"),
            "message", List.of("id"),
            "message_recipient", List.of("id"),
            "message_label", List.of("message_id", "label_id"),
            "attachment", List.of("id"));

    /** The format of {@code pg_export_snapshot()}: virtual transaction id and number of the snapshot. */
    private static final java.util.regex.Pattern SNAPSHOT_ID = java.util.regex.Pattern.compile("^[0-9A-F]+-[0-9A-F]+-[0-9]+$");

    private final Databases databases;
    private final Busy busy;
    private final Map<UUID, Check> checks = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ConsistencyService(Databases databases, Busy busy) {
        this.databases = databases;
        this.busy = busy;
    }

    private static final class Check {
        final UUID id = UUID.randomUUID();
        final ConsistencyCheckRequest request;
        final List<TableConsistency> tables = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile ConsistencyCheck.StatusEnum status = ConsistencyCheck.StatusEnum.QUEUED;
        volatile OffsetDateTime startedAt;
        volatile OffsetDateTime finishedAt;
        volatile String error;

        Check(ConsistencyCheckRequest request) {
            this.request = request;
        }
    }

    public ConsistencyCheck start(ConsistencyCheckRequest request) {
        databases.requireDifferent(request.getSourceDatabase(), request.getTargetDatabase());
        Handle source = databases.get(request.getSourceDatabase());
        Handle target = databases.get(request.getTargetDatabase());
        List<String> tables = request.getTables() == null || request.getTables().isEmpty() ? Tables.ALL : request.getTables();
        for (String table : tables) {
            if (!KEYS.containsKey(table)) {
                throw new BadRequestException("Unknown table '" + table + "', the tables are " + Tables.ALL);
            }
        }
        if (request.getChunkSize() < 100) {
            throw new BadRequestException("chunkSize must be at least 100");
        }
        if (request.getTargetSnapshot() != null && !SNAPSHOT_ID.matcher(request.getTargetSnapshot()).matches()) {
            throw new BadRequestException("targetSnapshot must be an id of pg_export_snapshot(), for example 00000003-0000001B-1");
        }
        Busy.Lease sourceLease = busy.acquire(request.getSourceDatabase(), "a consistency check");
        Busy.Lease targetLease;
        try {
            targetLease = busy.acquire(request.getTargetDatabase(), "a consistency check");
        } catch (ConflictException e) {
            sourceLease.close();
            throw e;
        }
        Check check = new Check(request);
        checks.put(check.id, check);
        executor.submit(() -> {
            try (sourceLease; targetLease) {
                run(check, source, target, tables);
            }
        });
        return view(check);
    }

    public List<ConsistencyCheck> list() {
        return checks.values().stream().map(this::view).toList();
    }

    public ConsistencyCheck get(UUID id) {
        return view(find(id));
    }

    public String csv(UUID id) {
        Check check = find(id);
        if (check.status == ConsistencyCheck.StatusEnum.QUEUED || check.status == ConsistencyCheck.StatusEnum.RUNNING) {
            throw new ConflictException("The check has not finished");
        }
        StringBuilder csv = new StringBuilder("tabelle,zeilen_quelle,zeilen_ziel,pruefsumme_quelle,pruefsumme_ziel,"
                + "fehlende_schluessel,zusaetzliche_schluessel,fk_verletzungen,sequenz_ok,ergebnis,ausgeschlossene_schluessel\n");
        for (TableConsistency table : check.tables) {
            csv.append(table.getTable()).append(',').append(table.getRowsSource()).append(',').append(table.getRowsTarget()).append(',')
                    .append(nullToEmpty(table.getChecksumSource())).append(',').append(nullToEmpty(table.getChecksumTarget())).append(',')
                    .append(nullToEmpty(table.getMissingKeys())).append(',').append(nullToEmpty(table.getAdditionalKeys())).append(',')
                    .append(nullToEmpty(table.getFkViolations())).append(',')
                    .append(table.getSequenceOk() == null ? "" : table.getSequenceOk() ? "ja" : "nein").append(',')
                    .append(table.getResult() == TableConsistency.ResultEnum.OK ? "ok" : "abweichung").append(',')
                    .append(nullToEmpty(table.getExcludedKeys())).append('\n');
        }
        return csv.toString();
    }

    private static String nullToEmpty(Object value) {
        return value == null ? "" : value.toString();
    }

    private Check find(UUID id) {
        Check check = checks.get(id);
        if (check == null) {
            throw new NotFoundException("No consistency check " + id);
        }
        return check;
    }

    private ConsistencyCheck view(Check check) {
        ConsistencyCheck view = new ConsistencyCheck(check.id, check.status, check.request);
        view.setStartedAt(check.startedAt);
        view.setFinishedAt(check.finishedAt);
        view.setTables(List.copyOf(check.tables));
        view.setError(check.error);
        if (check.status == ConsistencyCheck.StatusEnum.COMPLETED) {
            boolean ok = check.tables.stream().allMatch(table -> table.getResult() == TableConsistency.ResultEnum.OK);
            view.setResult(ok ? ConsistencyCheck.ResultEnum.OK : ConsistencyCheck.ResultEnum.DEVIATION);
        }
        return view;
    }

    // --- the check ----------------------------------------------------------------------------------------------

    private void run(Check check, Handle source, Handle target, List<String> tables) {
        check.startedAt = OffsetDateTime.now(ZoneOffset.UTC);
        check.status = ConsistencyCheck.StatusEnum.RUNNING;
        try (Connection sourceConnection = open(source, null); Connection targetConnection = open(target, check.request.getTargetSnapshot())) {
            Map<String, Long> violations = foreignKeyViolations(targetConnection);
            Map<String, Excluded> excluded = Boolean.TRUE.equals(check.request.getExcludeTargetWrites()) ? targetWrites(targetConnection, tables) : null;
            for (String table : tables) {
                check.tables.add(compare(table, sourceConnection, targetConnection, check.request.getChunkSize(), violations.getOrDefault(table, 0L),
                        excluded == null ? null : excluded.get(table)));
            }
            check.status = ConsistencyCheck.StatusEnum.COMPLETED;
        } catch (Exception e) {
            log.error("Consistency check {} failed", check.id, e);
            check.error = e.getMessage();
            check.status = ConsistencyCheck.StatusEnum.FAILED;
        } finally {
            check.finishedAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    /**
     * A read-only transaction with the settings that make the text of a row the same on both sides. With a {@code snapshot} (the id from
     * {@code pg_export_snapshot()} of another session of the same database) the transaction reads in that snapshot instead of a new one.
     */
    private static Connection open(Handle database, String snapshot) throws SQLException {
        Connection connection = database.dataSource().getConnection();
        try {
            connection.setAutoCommit(false);
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); // one snapshot for every query of the check
            if (snapshot != null) {
                importSnapshot(connection, snapshot);
            }
            setLocals(connection);
        } catch (SQLException | RuntimeException e) {
            connection.close();
            throw e;
        }
        return connection;
    }

    /**
     * {@code SET TRANSACTION SNAPSHOT} has to be the first statement of the transaction (before any query, the reads of the catalog
     * included), and it takes no parameter: the id is checked against the format of PostgreSQL and then written as a literal.
     */
    private static void importSnapshot(Connection connection, String snapshot) throws SQLException {
        if (!SNAPSHOT_ID.matcher(snapshot).matches()) {
            throw new IllegalArgumentException("targetSnapshot '" + snapshot + "' is not a snapshot id of pg_export_snapshot()");
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET TRANSACTION SNAPSHOT '" + snapshot + "'");
        } catch (SQLException e) {
            throw new IllegalStateException("The snapshot " + snapshot + " of the target cannot be imported: the transaction that exported it must "
                    + "still be open, in the same database (" + e.getMessage() + ")", e);
        }
    }

    private static void setLocals(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET LOCAL TIME ZONE 'UTC'");
            statement.execute("SET LOCAL DateStyle = 'ISO, YMD'");
            statement.execute("SET LOCAL IntervalStyle = 'iso_8601'");
            statement.execute("SET LOCAL bytea_output = 'hex'");
            statement.execute("SET LOCAL extra_float_digits = 1");
        }
    }

    /** The chunks of a table: number of the chunk, rows in it and the checksum of the rows. */
    private record Chunk(long rows, String checksum) {
    }

    /**
     * The keys of the rows that the application wrote on the target ({@code migration.target_writes}): one array per column of the primary
     * key, all of the same length. The tables of the application have only bigint keys.
     */
    private record Excluded(Long[][] columns) {
        long count() {
            return columns[0].length;
        }
    }

    /** The condition that leaves the excluded keys out of a query on {@code table t}, empty if there is nothing to leave out. */
    private static String exclusion(String table, Excluded excluded) {
        if (excluded == null || excluded.count() == 0) {
            return "";
        }
        List<String> key = KEYS.get(table);
        StringBuilder arrays = new StringBuilder();
        StringBuilder names = new StringBuilder();
        StringBuilder match = new StringBuilder();
        for (int i = 0; i < key.size(); i++) {
            arrays.append(i > 0 ? ", " : "").append("?::bigint[]");
            names.append(i > 0 ? ", " : "").append("c").append(i);
            match.append(i > 0 ? " AND " : "").append("x.c").append(i).append(" = t.").append(key.get(i));
        }
        return "NOT EXISTS (SELECT 1 FROM unnest(" + arrays + ") AS x(" + names + ") WHERE " + match + ")";
    }

    private static void bindExcluded(Connection connection, PreparedStatement statement, Excluded excluded) throws SQLException {
        if (excluded == null || excluded.count() == 0) {
            return;
        }
        for (int i = 0; i < excluded.columns().length; i++) {
            statement.setArray(i + 1, connection.createArrayOf("bigint", excluded.columns()[i]));
        }
    }

    /**
     * Reads the keys that the application wrote on the target, per table. The check cannot do without them when it is asked to leave them
     * out, so a missing table or a missing right fails the check with a message that says what is needed.
     */
    private static Map<String, Excluded> targetWrites(Connection target, List<String> tables) throws SQLException {
        Map<String, Excluded> result = new HashMap<>();
        for (String table : tables) {
            List<String> key = KEYS.get(table);
            String select = key.stream().map(column -> "(pk->>'" + column + "')::bigint").collect(Collectors.joining(", "));
            List<List<Long>> columns = new ArrayList<>();
            key.forEach(column -> columns.add(new ArrayList<>()));
            try (PreparedStatement statement = target.prepareStatement("SELECT " + select + " FROM migration.target_writes WHERE table_name = ?")) {
                statement.setString(1, "public." + table);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        for (int i = 0; i < key.size(); i++) {
                            columns.get(i).add(rows.getLong(i + 1));
                        }
                    }
                }
            } catch (SQLException e) {
                if ("42P01".equals(e.getSQLState()) || "42501".equals(e.getSQLState()) || "3F000".equals(e.getSQLState())) {
                    throw new IllegalStateException("excludeTargetWrites needs the table migration.target_writes in the target, with USAGE on the schema "
                            + "and SELECT on the table for the role of this service (" + e.getMessage() + ")", e);
                }
                throw e;
            }
            result.put(table, new Excluded(columns.stream().map(list -> list.toArray(new Long[0])).toArray(Long[][]::new)));
        }
        return result;
    }

    /** The chunks of a table: number of the chunk, rows in it and the checksum of the rows. */
    private static Map<Long, Chunk> chunks(Connection connection, String table, int size, Excluded excluded) throws SQLException {
        List<String> key = KEYS.get(table);
        String order = String.join(", ", key);
        String exclusion = exclusion(table, excluded);
        String sql = "SELECT " + key.get(0) + " / " + size + " AS chunk, count(*) AS n, md5(string_agg(md5(t::text), '' ORDER BY " + order
                + ")) AS h FROM " + table + " t" + (exclusion.isEmpty() ? "" : " WHERE " + exclusion) + " GROUP BY 1 ORDER BY 1";
        Map<Long, Chunk> chunks = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindExcluded(connection, statement, excluded);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    chunks.put(rows.getLong(1), new Chunk(rows.getLong(2), rows.getString(3)));
                }
            }
        }
        return chunks;
    }

    private static List<String> keys(Connection connection, String table, long chunk, int size, Excluded excluded) throws SQLException {
        List<String> key = KEYS.get(table);
        String columns = key.size() == 1 ? key.get(0) : "(" + String.join(", ", key) + ")";
        String exclusion = exclusion(table, excluded);
        String sql = "SELECT " + columns + "::text FROM " + table + " t WHERE " + key.get(0) + " >= " + chunk * size + " AND " + key.get(0)
                + " < " + (chunk + 1) * size + (exclusion.isEmpty() ? "" : " AND " + exclusion) + " ORDER BY " + String.join(", ", key);
        List<String> keys = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindExcluded(connection, statement, excluded);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    keys.add(rows.getString(1));
                }
            }
        }
        return keys;
    }

    private TableConsistency compare(String table, Connection source, Connection target, int size, long fkViolations, Excluded excluded)
            throws SQLException {
        Map<Long, Chunk> inSource = chunks(source, table, size, excluded);
        Map<Long, Chunk> inTarget = chunks(target, table, size, excluded);

        long rowsSource = inSource.values().stream().mapToLong(Chunk::rows).sum();
        long rowsTarget = inTarget.values().stream().mapToLong(Chunk::rows).sum();

        // Only the chunks that differ are narrowed down to keys (the keys of a ten-gigabyte table are not compared).
        long missing = 0;
        long additional = 0;
        java.util.TreeSet<Long> all = new java.util.TreeSet<>(inSource.keySet());
        all.addAll(inTarget.keySet());
        for (long chunk : all) {
            Chunk a = inSource.get(chunk);
            Chunk b = inTarget.get(chunk);
            if (a != null && b != null && a.rows() == b.rows() && a.checksum().equals(b.checksum())) {
                continue;
            }
            List<String> keysSource = a == null ? List.of() : keys(source, table, chunk, size, excluded);
            List<String> keysTarget = b == null ? List.of() : keys(target, table, chunk, size, excluded);
            java.util.Set<String> setSource = new java.util.HashSet<>(keysSource);
            java.util.Set<String> setTarget = new java.util.HashSet<>(keysTarget);
            missing += keysSource.stream().filter(key -> !setTarget.contains(key)).count();
            additional += keysTarget.stream().filter(key -> !setSource.contains(key)).count();
        }

        String checksumSource = total(inSource);
        String checksumTarget = total(inTarget);
        Boolean sequenceOk = Tables.WITH_SEQUENCE.contains(table) ? sequenceOk(target, table) : null;

        boolean ok = rowsSource == rowsTarget && checksumSource.equals(checksumTarget) && missing == 0 && additional == 0
                && fkViolations == 0 && !Boolean.FALSE.equals(sequenceOk);
        TableConsistency result = new TableConsistency(table, rowsSource, rowsTarget, ok ? TableConsistency.ResultEnum.OK : TableConsistency.ResultEnum.DEVIATION);
        result.setChecksumSource(checksumSource);
        result.setChecksumTarget(checksumTarget);
        result.setMissingKeys(missing);
        result.setAdditionalKeys(additional);
        result.setFkViolations(fkViolations);
        result.setSequenceOk(sequenceOk);
        result.setExcludedKeys(excluded == null ? null : excluded.count());
        return result;
    }

    /** One checksum of the table: the md5 of its chunks (so a source and a target with the same chunk size are comparable). */
    private static String total(Map<Long, Chunk> chunks) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            chunks.forEach((number, chunk) -> digest.update((number + ":" + chunk.rows() + ":" + chunk.checksum() + "\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** New records of the target must not collide: the next value of the sequence is above the highest key. */
    private static boolean sequenceOk(Connection target, String table) throws SQLException {
        try (Statement statement = target.createStatement()) {
            Long max;
            try (ResultSet rows = statement.executeQuery("SELECT max(id) FROM " + table)) {
                rows.next();
                max = rows.getObject(1, Long.class);
            }
            if (max == null) {
                return true;
            }
            try (ResultSet rows = statement.executeQuery("SELECT last_value, is_called FROM " + table + "_id_seq")) {
                rows.next();
                long last = rows.getLong(1);
                return rows.getBoolean(2) ? last >= max : last > max;
            }
        }
    }

    /** Rows of the target without their parent row, per table of the child (from the foreign keys in the catalog). */
    private static Map<String, Long> foreignKeyViolations(Connection target) throws SQLException {
        String catalog = "SELECT cl.relname, pl.relname, "
                + "(SELECT string_agg(quote_ident(a.attname), ',' ORDER BY k.ord) FROM unnest(c.conkey) WITH ORDINALITY k(attnum, ord) "
                + "JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.attnum), "
                + "(SELECT string_agg(quote_ident(a.attname), ',' ORDER BY k.ord) FROM unnest(c.confkey) WITH ORDINALITY k(attnum, ord) "
                + "JOIN pg_attribute a ON a.attrelid = c.confrelid AND a.attnum = k.attnum) "
                + "FROM pg_constraint c JOIN pg_class cl ON cl.oid = c.conrelid JOIN pg_class pl ON pl.oid = c.confrelid "
                + "WHERE c.contype = 'f' AND cl.relnamespace = 'public'::regnamespace";
        List<String[]> constraints = new ArrayList<>();
        try (Statement statement = target.createStatement(); ResultSet rows = statement.executeQuery(catalog)) {
            while (rows.next()) {
                constraints.add(new String[] {rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4)});
            }
        }
        Map<String, Long> violations = new LinkedHashMap<>();
        for (String[] fk : constraints) {
            String[] child = fk[2].split(",");
            String[] parent = fk[3].split(",");
            StringBuilder notNull = new StringBuilder();
            StringBuilder join = new StringBuilder();
            for (int i = 0; i < child.length; i++) {
                notNull.append(i > 0 ? " AND " : "").append("c.").append(child[i]).append(" IS NOT NULL");
                join.append(i > 0 ? " AND " : "").append("p.").append(parent[i]).append(" = c.").append(child[i]);
            }
            String sql = "SELECT count(*) FROM " + fk[0] + " c WHERE " + notNull + " AND NOT EXISTS (SELECT 1 FROM " + fk[1] + " p WHERE " + join + ")";
            try (Statement statement = target.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
                rows.next();
                violations.merge(fk[0], rows.getLong(1), Long::sum);
            }
        }
        return violations;
    }

    @PreDestroy
    void close() {
        executor.close();
    }
}
