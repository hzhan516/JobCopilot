package io.jobcopilot.resumeassistant.configuration.schema;

import org.flywaydb.core.Flyway;
import org.springframework.core.env.StandardEnvironment;

import java.time.Duration;

/**
 * Runs the upgrade without starting the application: the Compose {@code db-migrate} step, started through
 * Spring Boot's PropertiesLauncher with this class as {@code loader.main}.
 */
public final class SchemaUpgradeCommand {

    // PostgreSQL reports healthy while a first initialization still refuses TCP connections.
    private static final Duration CONNECT_RETRY = Duration.ofMinutes(2);

    private SchemaUpgradeCommand() {
    }

    public static void main(String... args) {
        StandardEnvironment environment = new StandardEnvironment();
        UpgradeSettings.require(environment);
        Flyway flyway = Flyway.configure()
                .dataSource(required(environment, "SPRING_DATASOURCE_URL"),
                        required(environment, "SPRING_DATASOURCE_USERNAME"),
                        required(environment, "SPRING_DATASOURCE_PASSWORD"))
                .locations("classpath:db/migration")
                .connectRetries((int) CONNECT_RETRY.toSeconds())
                .connectRetriesInterval(5)
                .load();
        // Flyway applies the retry settings to its own connections only, so connect through it first.
        flyway.info();
        new SchemaUpgrader(flyway,
                environment.getProperty("LLM_EMBEDDING_MODEL_DIMENSION", Integer.class, 1536)).upgrade();
    }

    private static String required(StandardEnvironment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new SchemaUpgradeException(key + " is required");
        }
        return value;
    }
}
