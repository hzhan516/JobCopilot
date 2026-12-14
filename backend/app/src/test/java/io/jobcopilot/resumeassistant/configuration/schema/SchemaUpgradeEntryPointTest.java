package io.jobcopilot.resumeassistant.configuration.schema;

import io.jobcopilot.resumeassistant.Application;
import io.jobcopilot.resumeassistant.integration.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Both real entry points, the application start and the Compose command, go through the upgrader. */
@Testcontainers
@DisplayName("Schema upgrade entry points")
class SchemaUpgradeEntryPointTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg15");

    static {
        AbstractIntegrationTest.configureContainerRuntime();
    }

    @Test
    @DisplayName("Starting the application on a foreign database fails before anything is written")
    void applicationStartRefusesForeignDatabase() throws SQLException {
        String url = database("foreign_start");
        JdbcTemplate jdbc = jdbc(url);
        jdbc.execute("CREATE TABLE notes (id INT)");
        String[] arguments = {
                "--spring.profiles.active=dev",
                "--server.port=0",
                "--spring.datasource.url=" + url,
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--JWT_SECRET=synthetic-test-secret-of-more-than-32-characters",
                "--ADMIN_EMAIL=synthetic@example.invalid",
                "--ADMIN_PASSWORD=synthetic-test-password",
                "--STORAGE_TYPE=local",
                "--LOCAL_STORAGE_BASE_PATH=target/schema-entry-point"
        };

        // Logback reads this from system properties; the default would write inside the source tree.
        System.setProperty("LOG_PATH", "target/schema-entry-point/logs");
        try {
            assertThatThrownBy(() -> new SpringApplicationBuilder(Application.class).run(arguments))
                    .rootCause().isInstanceOf(SchemaUpgradeException.class)
                    .hasMessageContaining("nothing was changed");
        } finally {
            System.clearProperty("LOG_PATH");
        }

        assertThat(jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public'", String.class))
                .containsExactly("notes");
    }

    @Test
    @DisplayName("The command upgrades a database from environment-style settings")
    void commandUpgrades() throws SQLException {
        String url = database("command_upgrade");
        Map<String, String> settings = Map.of(
                "SPRING_DATASOURCE_URL", url,
                "SPRING_DATASOURCE_USERNAME", POSTGRES.getUsername(),
                "SPRING_DATASOURCE_PASSWORD", POSTGRES.getPassword());
        settings.forEach(System::setProperty);
        try {
            SchemaUpgradeCommand.main();
        } finally {
            settings.keySet().forEach(System::clearProperty);
        }

        assertThat(jdbc(url).queryForList("SELECT version FROM flyway_schema_history", String.class))
                .hasSize(33).containsAll(List.of("1", "33"));
    }

    private static JdbcTemplate jdbc(String url) {
        return new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static String database(String name) throws SQLException {
        try (Connection admin = POSTGRES.createConnection(""); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        return POSTGRES.getJdbcUrl().replaceAll("/[^/?]*(\\?|$)", "/" + name + "$1");
    }
}
