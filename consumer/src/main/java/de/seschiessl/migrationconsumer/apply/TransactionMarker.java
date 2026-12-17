package de.seschiessl.migrationconsumer.apply;

import java.util.Map;

/**
 * A {@code BEGIN} or {@code END} event of the transaction topic. Only the {@code END} has the counts.
 *
 * @param txId       the transaction id: the part of {@code id} before the colon ({@code "804:36940528"}), the part after it is the
 *                   LSN, which differs between BEGIN and END and from the events of the tables
 * @param eventCount all events of the transaction (END only)
 * @param perTable   events per table ({@code schema.table}) (END only)
 * @param tsMs       the commit time on the source, milliseconds since the epoch
 */
public record TransactionMarker(Kind kind, long txId, int eventCount, Map<String, Integer> perTable, long tsMs) {

    public enum Kind { BEGIN, END }
}
