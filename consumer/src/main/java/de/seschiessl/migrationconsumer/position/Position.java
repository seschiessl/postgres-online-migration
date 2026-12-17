package de.seschiessl.migrationconsumer.position;

import java.util.Map;

/**
 * Where the consumer is: the offset of the last {@code END} that it has applied in the transaction topic, and the next offset of
 * every partition of the table topics ({@code "topic-partition"}). It is stored in the same transaction of the target as the changes.
 */
public record Position(long transactionOffset, Map<String, Long> nextOffsets) {

    public static final Position NONE = new Position(-1, Map.of());
}
