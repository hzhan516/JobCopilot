package io.jobcopilot.resumeassistant.configuration.schema;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rebuilds every state {@link KnownSchemas} recognizes from its real source. After adding a migration,
 * regenerate with {@code -Dschema.manifest.write=true}.
 */
@Testcontainers
@DisplayName("Known schema manifest")
class KnownSchemasTest {

    private static final int DIMENSION = 1536;
    private static final Path MANIFEST = Path.of("src/main/resources/db/schema/known-states.txt");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg15");

    @Test
    @DisplayName("The old init.sql fixtures are the published snapshots")
    void fixturesAreUnchanged() throws Exception {
        // git show 9d84d24ec7f133c5cc3e46c720e2702fd7000a97:backend/app/src/main/resources/db/init.sql
        assertThat(sha256("db/fixtures/base-init.sql"))
                .isEqualTo("1827004d55502ffba8faf4a4131ed27348a92c60748ecfe0f00a7f2a2bb4e932");
        // git show ca4e44093c06c423c1ff6b7143c495d92ad60190:backend/app/src/main/resources/db/init.sql
        assertThat(sha256("db/fixtures/review-init.sql"))
                .isEqualTo("3eda2cd511e572ad33b3a58ba54380454ed5e164810c06923d4ab5083f27812c");
    }

    @Test
    @DisplayName("The shipped manifest matches the migrations and the old init.sql snapshot")
    void manifestMatchesItsSources() throws Exception {
        Map<String, List<Integer>> membership = new TreeMap<>();
        var all = migrations(POSTGRES.getDatabaseName(), null).info().all();
        int latest = Integer.parseInt(all[all.length - 1].getVersion().getVersion());

        try (Connection migrated = database("chain")) {
            for (int version = 1; version <= latest; version++) {
                migrations("chain", version).migrate();
                record(membership, "f", version, SchemaCatalog.read(migrated, DIMENSION));
            }
        }
        try (Connection old = database("old_init")) {
            run(old, "db/fixtures/base-init.sql");
            record(membership, "b", 24, SchemaCatalog.read(old, DIMENSION));
            for (int version = 25; version <= 32; version++) {
                Flyway.configure().dataSource(url("old_init"), POSTGRES.getUsername(), POSTGRES.getPassword())
                        .locations("classpath:db/migration").baselineVersion("24").baselineOnMigrate(true)
                        .target(MigrationVersion.fromVersion(String.valueOf(version))).load().migrate();
                record(membership, "b", version, SchemaCatalog.read(old, DIMENSION));
            }
        }
        String expected = render(membership);
        if (Boolean.getBoolean("schema.manifest.write")) {
            Files.createDirectories(MANIFEST.getParent());
            Files.writeString(MANIFEST, expected);
        }

        assertThat(Files.readString(MANIFEST)).isEqualTo(expected);
    }

    @Test
    @DisplayName("Replaying V25 to V32 on the old init.sql yields the init.sql that preceded V33")
    void replayedOldInitEqualsTheReviewedInit() throws Exception {
        try (Connection review = database("review_init")) {
            run(review, "db/fixtures/review-init.sql");
            assertThat(KnownSchemas.load().matches("b32", SchemaCatalog.read(review, DIMENSION))).isTrue();
        }
    }

    private static void record(Map<String, List<Integer>> membership, String family, int version, Set<String> lines) {
        for (String line : lines) {
            membership.computeIfAbsent(line + '\0' + family, key -> new ArrayList<>()).add(version);
        }
    }

    private static String render(Map<String, List<Integer>> membership) {
        Map<String, List<String>> ranges = new TreeMap<>();
        membership.forEach((key, versions) -> {
            String line = key.substring(0, key.indexOf('\0'));
            String family = key.substring(key.indexOf('\0') + 1);
            int start = versions.getFirst();
            for (int index = 0; index < versions.size(); index++) {
                if (index == versions.size() - 1 || versions.get(index + 1) != versions.get(index) + 1) {
                    ranges.computeIfAbsent(line, any -> new ArrayList<>()).add(family + start + "-" + versions.get(index));
                    start = index == versions.size() - 1 ? 0 : versions.get(index + 1);
                }
            }
        });
        StringBuilder text = new StringBuilder("# Generated by KnownSchemasTest; do not edit by hand.\n");
        new TreeSet<>(ranges.keySet()).forEach(line ->
                text.append(String.join(",", ranges.get(line))).append('\t').append(line).append('\n'));
        return text.toString();
    }

    private static Flyway migrations(String database, Integer target) {
        var configuration = Flyway.configure()
                .dataSource(url(database), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration");
        if (target != null) {
            configuration.target(MigrationVersion.fromVersion(String.valueOf(target)));
        }
        return configuration.load();
    }

    private static String url(String database) {
        return POSTGRES.getJdbcUrl().replaceAll("/[^/?]*(\\?|$)", "/" + database + "$1");
    }

    private static Connection database(String name) throws SQLException {
        try (Connection admin = POSTGRES.createConnection(""); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        return java.sql.DriverManager.getConnection(url(name), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void run(Connection connection, String resource) throws SQLException, IOException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(new ClassPathResource(resource).getContentAsString(StandardCharsets.UTF_8));
        }
    }

    private static String sha256(String resource) throws IOException, NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(new ClassPathResource(resource).getContentAsByteArray()));
    }
}
