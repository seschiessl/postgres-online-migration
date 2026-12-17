package de.seschiessl.migrationconsumer.catalog;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Base64;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Binds a value of a Debezium event (JSON without a schema) to a parameter of a statement. Every parameter is cast to the type of
 * its column in the target ({@code CAST(? AS type)}), so the consumer needs no schema in the messages: text, numbers and booleans
 * go in as their text form, {@code bytea} arrives as Base64 and goes in as bytes.
 *
 * <p>Debezium encodes some types in a way that needs the schema of the message to read (a {@code numeric} as the bytes of its
 * unscaled value, a {@code date} as days, a {@code timestamp} without time zone as microseconds). The consumer does not guess:
 * {@link #unsupportedReason} says which types it refuses, and the application does not start while the target has one.
 */
public final class ValueBinder {

    /** The text that Debezium sends instead of a TOASTed value that an update did not change. */
    public static final String UNAVAILABLE = "__debezium_unavailable_value";
    private static final String UNAVAILABLE_BASE64 = Base64.getEncoder().encodeToString(UNAVAILABLE.getBytes(java.nio.charset.StandardCharsets.UTF_8));

    private static final List<String> UNSUPPORTED_PREFIXES = List.of("numeric", "decimal", "money", "date", "time", "interval", "bit");

    private ValueBinder() {
    }

    /** Null if the type is supported, otherwise why not. */
    public static String unsupportedReason(String type) {
        if (type.endsWith("[]")) {
            return "arrays are not supported";
        }
        for (String prefix : UNSUPPORTED_PREFIXES) {
            if (type.equals(prefix) || type.startsWith(prefix + "(") || type.startsWith(prefix + " ")) {
                // "timestamp with time zone" is the one time type that Debezium sends as an ISO 8601 string
                if (type.equals("timestamp with time zone") || type.startsWith("timestamp(") && type.endsWith("with time zone")) {
                    return null;
                }
                return "Debezium encodes it so that the schema of the message is needed to read it";
            }
        }
        if (type.startsWith("timestamp") && !type.endsWith("with time zone")) {
            return "Debezium encodes it so that the schema of the message is needed to read it";
        }
        return null;
    }

    /** Whether this is the placeholder of an unchanged TOASTed value (as text, or as the Base64 of its bytes for {@code bytea}). */
    public static boolean isUnavailable(JsonNode value) {
        if (value == null || !value.isString()) {
            return false;
        }
        String text = value.asString();
        return text.equals(UNAVAILABLE) || text.equals(UNAVAILABLE_BASE64);
    }

    public static void bind(PreparedStatement ps, int index, ColumnInfo column, JsonNode value) throws SQLException {
        if (value == null || value.isNull()) {
            ps.setNull(index, Types.VARCHAR);
        } else if (column.type().equals("bytea")) {
            ps.setBytes(index, Base64.getDecoder().decode(value.asString()));
        } else if ((value.isObject() || value.isArray())) {
            ps.setString(index, value.toString());
        } else {
            ps.setString(index, value.asString());
        }
    }
}
