package io.jobcopilot.resumeassistant.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the production migration chain against the three kinds of existing database an upgrade meets.
 */
@Testcontainers
@DisplayName("Flyway migration compatibility")
class FlywayMigrationCompatibilityTest {

    private static final String LAST_VERSION_BEFORE_ADMIN_TABLES = "24";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg15")
            .withDatabaseName("postgres")
            .withUsername("resume_user")
            .withPassword("resume_pass");

    static {
        AbstractIntegrationTest.configureContainerRuntime();
    }

    @Test
    @DisplayName("An empty database migrates to the same columns that init.sql creates")
    void emptyDatabaseMatchesInitSql() throws Exception {
        DataSource migrated = freshDatabase("migrated_empty");
        flyway(migrated).migrate();
        DataSource bootstrapped = freshDatabase("bootstrapped_empty");
        runInitSql(bootstrapped);

        assertThat(columns(migrated)).isEqualTo(columns(bootstrapped));
    }

    @Test
    @DisplayName("A database migrated up to the last version before the duplicates upgrades to the latest")
    void legacyFlywayDatabaseUpgrades() throws Exception {
        DataSource legacy = freshDatabase("legacy_flyway");
        Flyway.configure().dataSource(legacy).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(LAST_VERSION_BEFORE_ADMIN_TABLES)).load().migrate();

        Flyway upgrade = flyway(legacy);
        upgrade.migrate();

        assertThat(upgrade.info().pending()).isEmpty();
        assertThat(tables(legacy)).contains("dynamic_config", "admin_audit_log", "outbox_message",
                "operational_error_events");
    }

    @Test
    @DisplayName("A database built from init.sql is baselined at the version init.sql represents")
    void initSqlDatabaseIsBaselined() throws Exception {
        DataSource bootstrapped = freshDatabase("bootstrapped_baseline");
        runInitSql(bootstrapped);

        Flyway flyway = Flyway.configure().dataSource(bootstrapped).locations("classpath:db/migration")
                .baselineOnMigrate(true).baselineVersion(latestVersion()).load();
        flyway.migrate();

        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
    }

    @Test
    @DisplayName("The production baseline default follows the newest migration")
    void productionBaselineDefaultIsCurrent() throws Exception {
        String prodConfig = new String(new ClassPathResource("application-prod.yml").getInputStream()
                .readAllBytes(), StandardCharsets.UTF_8);

        assertThat(prodConfig).contains("baseline-version: ${FLYWAY_BASELINE_VERSION:" + latestVersion() + "}");
    }

    private static Flyway flyway(DataSource dataSource) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load();
    }

    private static String latestVersion() {
        MigrationInfo[] all = Flyway.configure().locations("classpath:db/migration")
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()).load().info().all();
        return all[all.length - 1].getVersion().getVersion();
    }

    private static DataSource freshDatabase(String name) throws SQLException {
        try (Connection admin = POSTGRES.createConnection(""); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        String url = POSTGRES.getJdbcUrl().replaceAll("/[^/?]*(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void runInitSql(DataSource dataSource) throws SQLException, IOException {
        // The PostgreSQL driver sends the whole script at once, which keeps dollar-quoted bodies intact.
        String script = new String(new ClassPathResource("db/init.sql").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(script);
        }
    }

    private static Set<String> columns(DataSource dataSource) throws SQLException {
        return query(dataSource, "SELECT table_name || '.' || column_name || ' ' || data_type || ' ' || "
                + "coalesce(character_maximum_length::text, '') || ' ' || is_nullable "
                + "FROM information_schema.columns WHERE table_schema = 'public' "
                + "AND table_name <> 'flyway_schema_history'");
    }

    private static Set<String> tables(DataSource dataSource) throws SQLException {
        return query(dataSource, "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'");
    }

    private static Set<String> query(DataSource dataSource, String sql) throws SQLException {
        Set<String> rows = new TreeSet<>();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
        }
        return rows;
    }
}
