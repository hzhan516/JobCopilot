package io.jobcopilot.resumeassistant.configuration.schema;

import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Replaces Spring Boot's plain migrate call; it runs before JPA and every startup writer.
 */
@Configuration(proxyBeanMethods = false)
public class SchemaUpgradeConfiguration {

    @Bean
    FlywayMigrationStrategy verifiedSchemaUpgrade(Environment environment) {
        int dimension = environment.getProperty("app.embedding.dimension", Integer.class, 1536);
        boolean verifyOnly = environment.getProperty(UpgradeSettings.VERIFY_ONLY, Boolean.class, false);
        return flyway -> {
            SchemaUpgrader upgrader = new SchemaUpgrader(flyway, dimension);
            if (verifyOnly) {
                upgrader.verifyCurrent();
            } else {
                upgrader.upgrade();
            }
        };
    }
}
