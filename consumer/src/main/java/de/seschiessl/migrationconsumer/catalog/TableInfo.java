package de.seschiessl.migrationconsumer.catalog;

import java.util.List;
import java.util.Optional;

/** A table of the target: its columns in the order of the table and the columns of its primary key in the order of the key. */
public record TableInfo(String schema, String name, List<ColumnInfo> columns, List<String> keyColumns) {

    public String qualifiedName() {
        return quote(schema) + "." + quote(name);
    }

    /** {@code schema.name}, the key under which the catalog and the topics know the table. */
    public String id() {
        return schema + "." + name;
    }

    public Optional<ColumnInfo> column(String columnName) {
        return columns.stream().filter(c -> c.name().equals(columnName)).findFirst();
    }

    public static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
