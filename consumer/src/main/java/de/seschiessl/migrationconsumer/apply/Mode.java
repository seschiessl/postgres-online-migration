package de.seschiessl.migrationconsumer.apply;

/**
 * How a transaction of the source is applied.
 * <ul>
 *   <li>{@link #STRICT}: the whole transaction or nothing. An integrity violation cannot come from the order (the target is the state
 *       of the source before the transaction), so it is an error that ends the run.</li>
 *   <li>{@link #TOLERANT}: event by event, each behind a savepoint. An event that violates a constraint is skipped and counted. Before
 *       the start marker: the snapshot may be ahead of the stream.</li>
 *   <li>{@link #TARGET_LEADS}: like tolerant, and in addition an event of a row that the application has written on the target
 *       ({@code migration.target_writes}) is skipped and counted. After the flip of a cutover without a write freeze, when the source
 *       and the target are both written for a short time (section 4.2 of docs/i3-design.md): the target wins.</li>
 * </ul>
 */
public enum Mode { STRICT, TOLERANT, TARGET_LEADS }
