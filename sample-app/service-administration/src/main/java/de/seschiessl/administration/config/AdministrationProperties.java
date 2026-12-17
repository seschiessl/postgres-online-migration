package de.seschiessl.administration.config;

import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param dataDir      where the runs keep their files (the CSV files of the measurements)
 * @param seedWorkers  how many connections write in parallel when the database is filled
 * @param databases    the databases by alias (for example {@code source} and {@code target}); the connection behind an alias
 *                     is configuration: {@code ADMINISTRATION_DATABASES_SOURCE_URL}, {@code ..._USERNAME}, {@code ..._PASSWORD}
 */
@ConfigurationProperties("administration")
public record AdministrationProperties(
        @DefaultValue("./data") Path dataDir,
        @DefaultValue("4") int seedWorkers,
        @DefaultValue Map<String, Database> databases) {

    /**
     * @param url      JDBC URL; in the cluster with the plugin that signs in with a Microsoft Entra token
     * @param username in the cluster the name of the managed identity
     * @param password only for local runs
     * @param poolSize connections of the pool
     */
    public record Database(String url, String username, String password, @DefaultValue("8") int poolSize) {
    }
}
