package de.seschiessl.migrationconsumer.apply;

/** Events as Debezium writes them (JSON converter without the schema), built the same way for every test. */
public final class Events {

    private static final EventParser PARSER = new EventParser();
    private static long lsn = 1000;

    private Events() {
    }

    static ChangeEvent create(String table, long txId, int order, String after) {
        return event("c", table, "null", after, txId, order);
    }

    static ChangeEvent update(String table, long txId, int order, String after) {
        return event("u", table, "null", after, txId, order);
    }

    static ChangeEvent delete(String table, long txId, int order, String before) {
        return event("d", table, before, "null", txId, order);
    }

    private static ChangeEvent event(String op, String table, String before, String after, long txId, int order) {
        return PARSER.parseChange(json(op, table, before, after, txId, order));
    }

    /** The JSON that Debezium writes for an event of a table. */
    public static String json(String op, String table, String before, String after, long txId, int order) {
        lsn += 8;
        return """
                {"before": %s, "after": %s,
                 "source": {"schema": "%s", "table": "%s", "txId": %d, "lsn": %d, "snapshot": "false"},
                 "op": "%s", "ts_ms": 1795539035682,
                 "transaction": {"id": "%d:%d", "total_order": %d, "data_collection_order": 1}}
                """.formatted(before, after, table.contains(".") ? table.substring(0, table.indexOf('.')) : "public",
                table.contains(".") ? table.substring(table.indexOf('.') + 1) : table, txId, lsn, op, txId, lsn, order);
    }

    /** A row of the snapshot: op r, snapshot true, no transaction block. */
    public static String snapshotRow(String table, String after) {
        lsn += 8;
        return """
                {"before": null, "after": %s,
                 "source": {"schema": "public", "table": "%s", "txId": 803, "lsn": 1, "snapshot": "true"},
                 "op": "r", "ts_ms": 1795539035000}
                """.formatted(after, table);
    }

    /** The notification that Debezium sends when it has read a table. */
    public static String scanCompleted(String table, long rows) {
        return """
                {"id": "n-%s", "type": "TABLE_SCAN_COMPLETED", "aggregate_type": "Initial Snapshot",
                 "additional_data": {"scanned_collection": "public.%s", "total_rows_scanned": "%d", "connector_name": "x"}, "timestamp": 1}
                """.formatted(table, table, rows);
    }

    static SourceTransaction tx(long txId, ChangeEvent... events) {
        return new SourceTransaction(txId, java.util.List.of(events));
    }

    public static final String USER_1 = """
            {"id": 1, "username": "Ann", "display_name": "Ann Example", "created_at": "2026-11-24T10:00:00.123456Z"}""";
    static final String MAILBOX_1 = """
            {"user_id": 1, "address": "ann@example.org", "quota_bytes": 1073741824, "used_bytes": 0, "message_count": 0, "unread_count": 0}""";
    static final String FOLDER_1 = """
            {"id": 1, "user_id": 1, "parent_id": null, "name": "Inbox", "system": true}""";
}
