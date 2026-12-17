package de.seschiessl.migrationconsumer.catalog;

/**
 * A column of a table of the target.
 *
 * @param name      name of the column
 * @param type      the type as {@code format_type} prints it ("bigint", "citext", "recipient_kind", "timestamp with time zone"): the
 *                  target of the cast of the parameter
 * @param identity  an identity column (GENERATED ALWAYS or BY DEFAULT): written with OVERRIDING SYSTEM VALUE
 * @param generated a generated column: never written
 */
public record ColumnInfo(String name, String type, boolean identity, boolean generated) {
}
