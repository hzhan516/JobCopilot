package io.jobcopilot.resumeassistant.configuration.schema;

import io.jobcopilot.resumeassistant.configuration.AiChatSchemaHealthIndicator;
import io.jobcopilot.resumeassistant.integration.AbstractIntegrationTest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.actuate.health.Status;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Every existing database an upgrade meets either converges on the migrated schema or stays untouched.
 */
@Testcontainers
@DisplayName("Flyway migration compatibility")
class FlywayMigrationCompatibilityTest {

    private static final int DIMENSION = 1536;
    private static final String USER_ID = "00000000-0000-0000-0000-000000000001";
    private static final AtomicInteger DATABASES = new AtomicInteger();

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg15")
            .withDatabaseName("postgres")
            .withUsername("resume_user")
            .withPassword("resume_pass");

    static {
        AbstractIntegrationTest.configureContainerRuntime();
    }

    // ─── Supported starting states ───

    @Test
    @DisplayName("An empty database runs every migration and a second start changes nothing")
    void emptyDatabaseMigrates() throws Exception {
        DataSource database = freshDatabase();
        upgrade(database);

        assertConverged(database);
        assertThat(history(database)).startsWith("1 SQL").endsWith("34 SQL").hasSize(34);
        assertSecondStartChangesNothing(database);
    }

    @ParameterizedTest(name = "Migration history at V{0}")
    @ValueSource(ints = {24, 28, 32})
    @DisplayName("A migrated database upgrades along its history and keeps its records")
    void migratedDatabaseUpgrades(int version) throws Exception {
        DataSource database = freshDatabase();
        flyway(database, version).migrate();
        insertSampleUser(database);

        upgrade(database);

        assertConverged(database);
        assertThat(history(database)).endsWith("34 SQL").hasSize(34);
        assertSampleUserKept(database);
        assertSecondStartChangesNothing(database);
    }

    @Test
    @DisplayName("Upgrading to the purge schema quarantines unattributable commands and doubts claimed ones")
    void queuedCommandsAreClassifiedByThePurgeUpgrade() throws Exception {
        DataSource database = freshDatabase();
        flyway(database, 33).migrate();
        insertSampleUser(database);
        String insert = "INSERT INTO outbox_message (id, exchange, routing_key, payload, status) "
                + "VALUES ('%s', 'x', 'y', '%s', '%s')";
        runSql(database, insert.formatted("claimed", "{\"userId\":\"" + USER_ID + "\"}", "PROCESSING"));
        runSql(database, insert.formatted("orphan", "{\"jobId\":\"gone\"}", "PENDING"));
        runSql(database, insert.formatted("broken", "not json", "FAILED"));

        upgrade(database);
        upgrade(database);

        assertThat(new JdbcTemplate(database).queryForList(
                "SELECT id || ':' || status || ':' || coalesce(owner_user_id, '-') || ':' || (payload = '{}') "
                        + "FROM outbox_message ORDER BY id", String.class))
                .containsExactly("broken:DEAD:-:true", "claimed:FAILED:" + USER_ID + ":false", "orphan:DEAD:-:true");
        assertThat(new JdbcTemplate(database).queryForList(
                "SELECT user_id || ':' || kind || ':' || state FROM account_work", String.class))
                .containsExactly(USER_ID + ":SEND:UNCERTAIN");
        assertSampleUserKept(database);
    }

    @ParameterizedTest(name = "{0} is adopted at V{1}")
    @CsvSource({"db/fixtures/base-init.sql,24", "db/fixtures/review-init.sql,32", "db/init.sql,34"})
    @DisplayName("A database built from init.sql is recognized and keeps its records")
    void initSqlDatabaseUpgrades(String script, int level) throws Exception {
        DataSource database = freshDatabase();
        run(database, script);
        insertSampleUser(database);

        upgrade(database);

        assertConverged(database);
        assertThat(history(database)).startsWith(level + " BASELINE").hasSize(35 - level);
        assertSampleUserKept(database);
        assertSecondStartChangesNothing(database);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"db/fixtures/base-init.sql", "db/fixtures/review-init.sql"})
    @DisplayName("A database the old default baselined at V32 is repaired or left as it is")
    void databaseBaselinedAtV32IsRepaired(String script) throws Exception {
        DataSource database = freshDatabase();
        run(database, script);
        insertSampleUser(database);
        baseline(database, 32);

        upgrade(database);

        assertConverged(database);
        assertThat(history(database)).containsExactly("32 BASELINE", "33 SQL", "34 SQL");
        assertSampleUserKept(database);
        assertSecondStartChangesNothing(database);
    }

    @Test
    @DisplayName("An init.sql database with another embedding dimension is adopted")
    void configuredEmbeddingDimensionIsAccepted() throws Exception {
        DataSource database = freshDatabase();
        runSql(database, script("db/init.sql").replace("vector(1536)", "vector(768)"));

        new SchemaUpgrader(configured(database), 768).upgrade();

        assertThat(history(database)).containsExactly("34 BASELINE");
    }

    @ParameterizedTest(name = "restored copy of {0}")
    @ValueSource(strings = {"db/fixtures/base-init.sql", "db/fixtures/review-init.sql", "db/init.sql",
            "migrations", "upgraded", "falsely baselined"})
    @DisplayName("A database restored from a pg_dump backup is still recognized")
    void restoredBackupUpgrades(String origin) throws Exception {
        DataSource source = freshDatabase();
        switch (origin) {
            case "migrations" -> flyway(source, 32).migrate();
            case "upgraded" -> {
                run(source, "db/fixtures/base-init.sql");
                upgrade(source);
            }
            case "falsely baselined" -> {
                run(source, "db/fixtures/base-init.sql");
                baseline(source, 32);
            }
            default -> run(source, origin);
        }
        DataSource restored = freshDatabase();
        restore(source, restored);

        upgrade(restored);

        assertConverged(restored);
    }

    // ─── Concurrency and interruption ───

    @Test
    @DisplayName("Two instances starting together upgrade an old database exactly once")
    void concurrentUpgradesApplyOnce() throws Exception {
        DataSource database = freshDatabase();
        run(database, "db/fixtures/base-init.sql");
        Callable<Void> start = () -> {
            upgrade(database);
            return null;
        };

        try (var instances = Executors.newFixedThreadPool(2)) {
            for (var result : instances.invokeAll(List.of(start, start))) {
                result.get();
            }
        }

        assertConverged(database);
        assertThat(history(database)).startsWith("24 BASELINE").hasSize(11).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("An upgrade stopped by a failing migration resumes on the next start")
    void interruptedUpgradeResumes() throws Exception {
        DataSource database = freshDatabase();
        run(database, "db/fixtures/base-init.sql");
        DataSource impatient = withOptions(database, "-c%20lock_timeout%3D500ms");
        try (Connection blocker = database.getConnection(); Statement statement = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            // Blocks V29, after V25 to V28 have committed.
            statement.execute("LOCK TABLE outbox_message IN ACCESS SHARE MODE");

            assertThatThrownBy(() -> upgrade(impatient)).hasMessageContaining("lock timeout");
            blocker.rollback();
        }
        assertThat(history(database)).startsWith("24 BASELINE").endsWith("28 SQL");

        upgrade(database);

        assertConverged(database);
    }

    @ParameterizedTest(name = "init.sql plus psql replay up to V{0}")
    @ValueSource(ints = {25, 29, 31})
    @DisplayName("A development volume left half upgraded by the old psql step is completed")
    void partlyReplayedDevelopmentVolumeIsCompleted(int applied) throws Exception {
        DataSource database = freshDatabase();
        run(database, "db/fixtures/base-init.sql");
        replay(database, 25, applied);

        upgrade(database);

        assertConverged(database);
        assertThat(history(database)).startsWith("24 BASELINE");
    }

    // ─── Refusals ───

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            unknown non-empty database     | none   | CREATE TABLE notes (id INT)
            same-named foreign table       | none   | CREATE TABLE users (id SERIAL PRIMARY KEY, name TEXT)
            unknown extra object           | init   | CREATE VIEW emails AS SELECT email FROM users
            wrong delete action            | init   | ALTER TABLE admin_audit_log DROP CONSTRAINT admin_audit_log_admin_user_id_fkey, ADD CONSTRAINT admin_audit_log_admin_user_id_fkey FOREIGN KEY (admin_user_id) REFERENCES users(id) ON DELETE CASCADE
            wrong index definition         | init   | DROP INDEX idx_audit_log_created; CREATE INDEX idx_audit_log_created ON admin_audit_log(action)
            wrong vector dimension         | init   | ALTER TABLE job_vectors ALTER COLUMN embedding TYPE vector(8)
            partly applied script          | base   | ALTER TABLE dynamic_config DROP CONSTRAINT dynamic_config_updated_by_fkey
            newer release                  | chain  | INSERT INTO flyway_schema_history VALUES (99, '99', 'future', 'SQL', 'V99__future.sql', 1, 'x', now(), 1, true)
            failed migration               | chain  | UPDATE flyway_schema_history SET success = false WHERE version = '32'
            changed checksum               | chain  | UPDATE flyway_schema_history SET checksum = 1 WHERE version = '25'
            gap in the history             | chain  | DELETE FROM flyway_schema_history WHERE version = '12'
            damaged migrated schema        | chain  | DROP TABLE operational_error_events
            damaged V32 baseline           | falsey | ALTER TABLE users DROP COLUMN version
            """)
    @DisplayName("An unsupported database is refused twice without a single write")
    void unsupportedDatabaseIsUntouched(String description, String origin, String damage) throws Exception {
        DataSource database = freshDatabase();
        switch (origin) {
            case "init" -> run(database, "db/init.sql");
            case "base" -> run(database, "db/fixtures/base-init.sql");
            case "chain" -> flyway(database, 32).migrate();
            case "falsey" -> {
                run(database, "db/fixtures/base-init.sql");
                baseline(database, 32);
            }
            default -> {
            }
        }
        runSql(database, damage);
        String before = snapshot(database);

        for (int start = 0; start < 2; start++) {
            assertThatThrownBy(() -> upgrade(database)).as(description)
                    .isInstanceOf(SchemaUpgradeException.class).hasMessageContaining("nothing was changed");
        }

        assertThat(snapshot(database)).isEqualTo(before);
    }

    @Test
    @DisplayName("A refusal names the differing objects without repeating literals or function bodies")
    void refusalIsRedacted() throws Exception {
        DataSource database = freshDatabase();
        runSql(database, "CREATE TABLE notes (id INT, owner TEXT DEFAULT 'private-literal'); "
                + "CREATE FUNCTION audit() RETURNS TEXT LANGUAGE sql AS 'SELECT ''private-body''::text'");

        assertThatThrownBy(() -> upgrade(database))
                .hasMessageContaining("notes.owner")
                .hasMessageContaining("function audit()")
                .satisfies(refusal -> assertThat(refusal.getMessage()).doesNotContain("private"));
    }

    @Test
    @DisplayName("With Flyway disabled only a current database is accepted, and nothing is written")
    void verificationNeverWrites() throws Exception {
        DataSource outdated = freshDatabase();
        flyway(outdated, 32).migrate();
        DataSource unversioned = freshDatabase();
        run(unversioned, "db/init.sql");
        for (DataSource database : List.of(outdated, unversioned)) {
            String before = snapshot(database);

            assertThatThrownBy(() -> new SchemaUpgrader(configured(database), DIMENSION).verifyCurrent())
                    .hasMessageContaining("SPRING_FLYWAY_ENABLED");
            assertThat(snapshot(database)).isEqualTo(before);
        }
        upgrade(outdated);

        new SchemaUpgrader(configured(outdated), DIMENSION).verifyCurrent();
    }

    // ─── Deletion keeps history; readiness notices damage ───

    @Test
    @DisplayName("Deleting a user row keeps audit entries and configuration values without the reference")
    void deletingAUserKeepsHistory() throws Exception {
        DataSource database = freshDatabase();
        run(database, "db/fixtures/base-init.sql");
        baseline(database, 32);
        upgrade(database);
        insertSampleUser(database);
        JdbcTemplate jdbc = new JdbcTemplate(database);
        jdbc.update("INSERT INTO admin_audit_log (admin_user_id, action) VALUES (?::uuid, 'SYNTHETIC')", USER_ID);
        jdbc.update("UPDATE dynamic_config SET updated_by = ?::uuid WHERE config_key = 'captcha.enabled'", USER_ID);

        jdbc.update("DELETE FROM users WHERE id = ?::uuid", USER_ID);

        assertThat(jdbc.queryForList("SELECT admin_user_id FROM admin_audit_log", Object.class))
                .containsExactly((Object) null);
        assertThat(jdbc.queryForObject("SELECT updated_by FROM dynamic_config WHERE config_key = 'captcha.enabled'",
                Object.class)).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "DROP TABLE admin_audit_log",
            "DROP INDEX idx_audit_log_admin",
            "DROP INDEX idx_job_vectors_fts",
            "ALTER TABLE job_vectors DROP COLUMN source_file",
            "ALTER TABLE operational_error_events DROP CONSTRAINT uk_operational_error_attempt",
            "ALTER TABLE dynamic_config DROP CONSTRAINT dynamic_config_updated_by_fkey"
    })
    @DisplayName("Readiness reports a missing key object")
    void readinessReportsMissingObjects(String damage) throws Exception {
        DataSource database = freshDatabase();
        upgrade(database);
        AiChatSchemaHealthIndicator readiness = new AiChatSchemaHealthIndicator(new JdbcTemplate(database));
        assertThat(readiness.health().getStatus()).isEqualTo(Status.UP);

        runSql(database, damage);

        assertThat(readiness.health().getStatus()).isEqualTo(Status.DOWN);
    }

    // ─── Helpers ───

    private static Flyway configured(DataSource database) {
        return Flyway.configure().dataSource(database).locations("classpath:db/migration").load();
    }

    private static Flyway flyway(DataSource database, int target) {
        return Flyway.configure().dataSource(database).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(String.valueOf(target))).load();
    }

    private static void upgrade(DataSource database) {
        new SchemaUpgrader(configured(database), DIMENSION).upgrade();
    }

    private static void baseline(DataSource database, int version) {
        Flyway.configure().dataSource(database).locations("classpath:db/migration")
                .baselineVersion(String.valueOf(version)).load().baseline();
    }

    /** What the previous Compose step did: each script through psql, one statement at a time. */
    private static void replay(DataSource database, int from, int to) throws Exception {
        for (int version : IntStream.rangeClosed(from, to).toArray()) {
            String prefix = "V" + version + "__";
            var migration = java.util.Arrays.stream(configured(database).info().all())
                    .filter(info -> info.getScript().startsWith(prefix)).findFirst().orElseThrow();
            run(database, "db/migration/" + migration.getScript());
        }
    }

    private static void assertConverged(DataSource database) throws Exception {
        try (Connection connection = database.getConnection()) {
            assertThat(SchemaCatalog.read(connection, DIMENSION))
                    .isEqualTo(KnownSchemas.load().states().get("f34"));
        }
        assertThat(configured(database).info().pending()).isEmpty();
    }

    private static void assertSecondStartChangesNothing(DataSource database) throws Exception {
        String before = snapshot(database);
        upgrade(database);
        assertThat(snapshot(database)).isEqualTo(before);
    }

    private static List<String> history(DataSource database) {
        return new JdbcTemplate(database).queryForList(
                "SELECT version || ' ' || type FROM flyway_schema_history ORDER BY installed_rank", String.class);
    }

    private static void insertSampleUser(DataSource database) {
        new JdbcTemplate(database).update(
                "INSERT INTO users (id, email) VALUES (?::uuid, 'synthetic@example.invalid')", USER_ID);
    }

    private static void assertSampleUserKept(DataSource database) {
        assertThat(new JdbcTemplate(database).queryForList("SELECT email FROM users", String.class))
                .containsExactly("synthetic@example.invalid");
    }

    /**
     * Catalog entries with the transaction that last wrote them, plus the content of every table:
     * equal snapshots mean no DDL and no row change happened in between.
     */
    private static String snapshot(DataSource database) {
        JdbcTemplate jdbc = new JdbcTemplate(database);
        StringBuilder snapshot = new StringBuilder(String.join("\n", jdbc.queryForList("""
                SELECT 'class ' || c.relname || ' ' || c.oid || ' ' || c.xmin FROM pg_class c
                  JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public'
                UNION ALL SELECT 'constraint ' || co.conname || ' ' || co.oid || ' ' || co.xmin FROM pg_constraint co
                  JOIN pg_namespace n ON n.oid = co.connamespace WHERE n.nspname = 'public'
                UNION ALL SELECT 'column ' || a.attrelid || '.' || a.attname || ' ' || a.xmin FROM pg_attribute a
                  JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
                  WHERE n.nspname = 'public'
                ORDER BY 1
                """, String.class)));
        List<String> tables = jdbc.queryForList("SELECT tablename FROM pg_tables WHERE schemaname = 'public' "
                + "ORDER BY 1", String.class);
        for (String table : tables) {
            snapshot.append('\n').append(table).append(' ').append(jdbc.queryForObject(
                    "SELECT coalesce(md5(string_agg(t::text || t.xmin::text, ',' ORDER BY t::text)), '') FROM "
                            + table + " t", String.class));
        }
        return snapshot.toString();
    }

    private static void restore(DataSource source, DataSource target) throws Exception {
        String copy = "pg_dump -U resume_user " + name(source)
                + " | psql -q -v ON_ERROR_STOP=1 -U resume_user -d " + name(target);
        var result = POSTGRES.execInContainer("sh", "-c", copy);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    }

    private static String name(DataSource database) {
        String url = ((DriverManagerDataSource) database).getUrl();
        return url.substring(url.lastIndexOf('/') + 1).split("[?]")[0];
    }

    private static DataSource freshDatabase() throws SQLException {
        String name = "upgrade_" + DATABASES.incrementAndGet();
        try (Connection admin = POSTGRES.createConnection(""); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        String url = POSTGRES.getJdbcUrl().replaceAll("/[^/?]*(\\?|$)", "/" + name + "$1");
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static DataSource withOptions(DataSource database, String options) {
        DriverManagerDataSource source = (DriverManagerDataSource) database;
        String url = source.getUrl() + (source.getUrl().contains("?") ? "&" : "?") + "options=" + options;
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void run(DataSource database, String resource) throws SQLException, IOException {
        runSql(database, script(resource));
    }

    private static String script(String resource) throws IOException {
        return new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8);
    }

    // The PostgreSQL driver sends the whole script at once, which keeps dollar-quoted bodies intact.
    private static void runSql(DataSource database, String sql) throws SQLException {
        try (Connection connection = database.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
