package de.seschiessl.migrationconsumer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** The own consumer of iteration 3: applies the transactions of the source from Kafka to the target in the order of their commits. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MigrationConsumerApplication {

    public static void main(String[] args) {
        SpringApplication.run(MigrationConsumerApplication.class, args);
    }
}
