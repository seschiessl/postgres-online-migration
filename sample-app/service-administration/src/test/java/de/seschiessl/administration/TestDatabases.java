package de.seschiessl.administration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL 18 for all tests, with the roles of the real setup: {@code mailbox} owns the tables (service-mailbox
 * runs the migrations), {@code administration} is not a superuser and only has the rights on the tables that it is
 * granted. The schema is a copy of the migration of service-mailbox ({@code mailbox-schema.sql}).
 */
public final class TestDatabases {

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18");

    static {
        POSTGRES.start();
        try {
            try (Connection connection = connect("postgres", POSTGRES.getUsername(), POSTGRES.getPassword());
                    Statement statement = connection.createStatement()) {
                statement.execute("CREATE ROLE mailbox LOGIN PASSWORD 'mailbox'");
                statement.execute("CREATE ROLE administration LOGIN PASSWORD 'administration'");
            }
            create("mailbox_source");
            create("mailbox_target");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private TestDatabases() {
    }

    static Connection connect(String database, String user, String password) throws SQLException {
        return DriverManager.getConnection(
                "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/" + database, user, password);
    }

    private static void create(String database) throws SQLException {
        try (Connection connection = connect("postgres", POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database + " OWNER mailbox");
        }
        try (Connection connection = connect(database, POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION citext");
            statement.execute("CREATE EXTENSION pg_trgm");
        }
        try (Connection connection = connect(database, "mailbox", "mailbox")) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("mailbox-schema.sql"));
            try (Statement statement = connection.createStatement()) {
                statement.execute("GRANT ALL ON ALL TABLES IN SCHEMA public TO administration");
                statement.execute("GRANT ALL ON ALL SEQUENCES IN SCHEMA public TO administration");
            }
        }
    }

    /** Points the aliases {@code source} and {@code target} of the service at the two databases. */
    public static void register(DynamicPropertyRegistry registry) {
        for (String alias : new String[] {"source", "target"}) {
            registry.add("administration.databases." + alias + ".url",
                    () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/mailbox_" + alias);
            registry.add("administration.databases." + alias + ".username", () -> "administration");
            registry.add("administration.databases." + alias + ".password", () -> "administration");
        }
        registry.add("administration.data-dir", () -> System.getProperty("java.io.tmpdir") + "/administration-test");
    }
}
