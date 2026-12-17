package de.seschiessl.administration.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import de.seschiessl.administration.config.AdministrationProperties;
import de.seschiessl.administration.db.Errors.BadRequestException;
import de.seschiessl.administration.db.Errors.NotFoundException;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The databases of the configuration by alias. A connection is opened when the alias is used for the first time. */
@Component
public class Databases {

    /** A database: its alias, the pool and a client on it. */
    public record Handle(String alias, DataSource dataSource, JdbcClient jdbc) {
    }

    private final Map<String, AdministrationProperties.Database> configured;
    private final Map<String, Handle> open = new ConcurrentHashMap<>();

    public Databases(AdministrationProperties properties) {
        this.configured = properties.databases();
    }

    /** The database with this alias; 404 if the alias is not configured. */
    public Handle get(String alias) {
        AdministrationProperties.Database config = configured.get(alias);
        if (config == null || config.url() == null || config.url().isBlank()) {
            throw new NotFoundException("The database '" + alias + "' is not configured (configured: " + configured.keySet() + ")");
        }
        return open.computeIfAbsent(alias, name -> {
            HikariConfig pool = new HikariConfig();
            pool.setPoolName("db-" + name);
            pool.setJdbcUrl(config.url());
            pool.setUsername(config.username());
            pool.setPassword(config.password());
            pool.setMaximumPoolSize(config.poolSize());
            // Every new connection asks for a new token when it signs in with Microsoft Entra: stay below its validity.
            pool.setMaxLifetime(1_800_000);
            // The statements in this service can be long (the seed, a checksum of a large table).
            pool.setConnectionTimeout(30_000);
            HikariDataSource dataSource = new HikariDataSource(pool);
            return new Handle(name, dataSource, JdbcClient.create(dataSource));
        });
    }

    /** Two different aliases, for comparisons. */
    public void requireDifferent(String first, String second) {
        if (first.equals(second)) {
            throw new BadRequestException("The source and the target must be different databases");
        }
    }

    @PreDestroy
    void close() {
        open.values().forEach(handle -> ((HikariDataSource) handle.dataSource()).close());
    }
}
