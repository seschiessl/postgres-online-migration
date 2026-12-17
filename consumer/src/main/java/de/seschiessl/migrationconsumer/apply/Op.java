package de.seschiessl.migrationconsumer.apply;

/** The operation of a change event of Debezium: {@code c} create, {@code u} update, {@code d} delete, {@code r} row of the snapshot. */
public enum Op {
    CREATE, UPDATE, DELETE, READ;

    public static Op of(String code) {
        return switch (code) {
            case "c" -> CREATE;
            case "u" -> UPDATE;
            case "d" -> DELETE;
            case "r" -> READ;
            default -> throw new IllegalArgumentException("Unknown operation '" + code + "' in a change event");
        };
    }
}
