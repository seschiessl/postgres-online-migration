package de.seschiessl.migrationconsumer.apply;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** A real PostgreSQL 18 with the schema of the mailbox service (V1 of Flyway) and the helper schema of the consumer. */
public final class TargetDatabase {

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18");

    static {
        POSTGRES.start();
    }

    private TargetDatabase() {
    }

    public static PGSimpleDataSource dataSource() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        return ds;
    }

    /** Drops everything and creates the schema again: every test starts from an empty target. */
    public static void reset() throws SQLException, IOException {
        try (Connection c = dataSource().getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS migration CASCADE; DROP SCHEMA public CASCADE; CREATE SCHEMA public; DROP TYPE IF EXISTS recipient_kind CASCADE");
            s.execute(resource("/db/V1__schema.sql"));
            s.execute(resource("/migration-schema.sql").replace("\r", ""));
        }
    }

    private static String resource(String name) throws IOException {
        try (var in = TargetDatabase.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
