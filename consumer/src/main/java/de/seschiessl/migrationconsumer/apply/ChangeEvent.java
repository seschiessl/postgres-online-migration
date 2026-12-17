package de.seschiessl.migrationconsumer.apply;

import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * A change event of one row, from the topic of its table.
 *
 * @param before     the old key (only the key columns with the default replica identity), empty for create and read
 * @param after      the new row, empty for delete
 * @param txId       the transaction of the source ({@code source.txId}), 0 for the rows of the snapshot
 * @param lsn        the position of the change in the WAL of the source ({@code source.lsn})
 * @param totalOrder the position of the event in its transaction ({@code transaction.total_order}), 0 for the snapshot
 */
public record ChangeEvent(String schema, String table, Op op, Map<String, JsonNode> before, Map<String, JsonNode> after,
                          long txId, long lsn, int totalOrder, boolean snapshot) {

    public String tableId() {
        return schema + "." + table;
    }
}
