package de.seschiessl.migrationconsumer.apply;

import java.util.List;

/** All events of one transaction of the source, in the order of {@code total_order}. */
public record SourceTransaction(long txId, List<ChangeEvent> events) {
}
