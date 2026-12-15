package io.jobcopilot.resumeassistant.configuration.schema;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.ValidateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * The only path that changes an existing database: it recognizes the schema under a database-wide
 * lock before writing anything, then lets Flyway apply the missing versions.
 */
public class SchemaUpgrader {

    private static final Logger log = LoggerFactory.getLogger(SchemaUpgrader.class);

    private static final long LOCK_KEY = 0x4A6F62436F70696CL;
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration LOCK_POLL = Duration.ofSeconds(1);
    /** Oldest version an init.sql bootstrap can stand for; V25 introduced the management tables. */
    private static final int OLDEST_BOOTSTRAP_LEVEL = 24;
    /** The level the previous production default baselined every unversioned database at. */
    private static final int OLD_DEFAULT_BASELINE = 32;
    private static final int REPORTED_DIFFERENCES = 10;

    private final Flyway flyway;
    private final int embeddingDimension;
    private final KnownSchemas known = KnownSchemas.load();

    public SchemaUpgrader(Flyway flyway, int embeddingDimension) {
        this.flyway = Flyway.configure(flyway.getConfiguration().getClassLoader())
                .configuration(flyway.getConfiguration())
                .baselineOnMigrate(false)
                .load();
        this.embeddingDimension = embeddingDimension;
    }

    /** Recognizes the database and brings it to the newest version, or changes nothing and throws. */
    public void upgrade() {
        underLock(connection -> {
            OptionalInt baseline = plan(connection);
            baseline.ifPresent(this::baselineAt);
            flyway.migrate();
        });
    }

    /** For a start with Flyway disabled: accepts only a database that is already current. */
    public void verifyCurrent() {
        underLock(connection -> {
            if (readHistory(connection).isEmpty() || plan(connection).isPresent() || flyway.info().pending().length > 0) {
                throw new SchemaUpgradeException("Flyway is disabled and the database is not up to date. "
                        + "Remove SPRING_FLYWAY_ENABLED=false or run the db-migrate service first.");
            }
        });
    }

    /** @return the version to baseline at first, empty when the history already covers the database */
    private OptionalInt plan(Connection connection) throws SQLException {
        requirePublicSchema(connection);
        List<HistoryEntry> history = readHistory(connection);
        Set<String> actual = SchemaCatalog.read(connection, embeddingDimension);
        if (!history.isEmpty()) {
            checkHistory(history, actual);
            return OptionalInt.empty();
        }
        return actual.isEmpty() ? OptionalInt.empty() : OptionalInt.of(adoptionLevel(actual));
    }

    /** A database without history is adopted at the version its structure is equivalent to. */
    private int adoptionLevel(Set<String> actual) {
        if (known.matches("f" + latestVersion(), actual)) {
            return latestVersion();
        }
        if (known.matches("b" + OLD_DEFAULT_BASELINE, actual)) {
            return OLD_DEFAULT_BASELINE;
        }
        // Anything short of V32 replays from V25: those scripts tolerate the objects already there.
        boolean partial = IntStream.range(OLDEST_BOOTSTRAP_LEVEL, OLD_DEFAULT_BASELINE)
                .anyMatch(level -> known.matches("b" + level, actual));
        if (partial) {
            return OLDEST_BOOTSTRAP_LEVEL;
        }
        throw refusal("The database has no migration history and its schema is not a supported one", actual);
    }

    private void checkHistory(List<HistoryEntry> history, Set<String> actual) {
        checkHistoryRows(history);
        ValidateResult validation = Flyway.configure(flyway.getConfiguration().getClassLoader())
                .configuration(flyway.getConfiguration())
                .ignoreMigrationPatterns("*:pending")
                .load()
                .validateWithResult();
        if (!validation.validationSuccessful) {
            throw new SchemaUpgradeException("The migration history does not match the shipped migrations; "
                    + "nothing was changed: " + validation.getAllErrorMessages());
        }
        HistoryEntry first = history.getFirst();
        int current = history.getLast().version();
        boolean matches = known.matches("f" + current, actual)
                || first.baseline() && matchesBootstrap(first.version(), current, actual);
        if (!matches) {
            throw refusal("The schema does not match its migration history at version " + current, actual);
        }
    }

    private void checkHistoryRows(List<HistoryEntry> history) {
        if (history.stream().anyMatch(entry -> !entry.success())) {
            throw new SchemaUpgradeException("The migration history records a failed migration; nothing was "
                    + "changed. Restore the backup taken before that upgrade.");
        }
        if (history.getLast().version() > latestVersion()) {
            throw new SchemaUpgradeException("The database is at version " + history.getLast().version()
                    + ", newer than this release (" + latestVersion() + "); nothing was changed. Deploy the "
                    + "release that created it or restore a matching backup.");
        }
        boolean contiguous = IntStream.range(0, history.size()).allMatch(index ->
                history.get(index).version() == history.getFirst().version() + index
                        && (index == 0 || !history.get(index).baseline()));
        boolean started = history.getFirst().baseline() || history.getFirst().version() == 1;
        if (!contiguous || !started) {
            throw new SchemaUpgradeException("The migration history has gaps or duplicates; nothing was changed. "
                    + "Restore a consistent backup.");
        }
    }

    private boolean matchesBootstrap(int baseline, int current, Set<String> actual) {
        // A V32 baseline with nothing applied after it may sit on a schema that never ran V25 to V32;
        // V33 repairs that. Otherwise the schema must not lag behind what the history claims.
        boolean falseBaseline = baseline == OLD_DEFAULT_BASELINE && current == OLD_DEFAULT_BASELINE;
        int lowest = falseBaseline ? OLDEST_BOOTSTRAP_LEVEL : Math.max(current, OLDEST_BOOTSTRAP_LEVEL);
        return baseline >= OLDEST_BOOTSTRAP_LEVEL && IntStream.rangeClosed(lowest, OLD_DEFAULT_BASELINE)
                .anyMatch(level -> known.matches("b" + level, actual));
    }

    private SchemaUpgradeException refusal(String reason, Set<String> actual) {
        String closest = known.closest(actual);
        Set<String> expected = known.states().get(closest);
        String missing = expected.stream().filter(line -> !actual.contains(line))
                .limit(REPORTED_DIFFERENCES).map(line -> "\n  missing: " + redact(line)).reduce("", String::concat);
        String unexpected = actual.stream().filter(line -> !expected.contains(line))
                .limit(REPORTED_DIFFERENCES).map(line -> "\n  unexpected: " + redact(line)).reduce("", String::concat);
        return new SchemaUpgradeException(reason + "; nothing was changed. Back up the database (pg_dump), then "
                + "restore a supported backup or reconcile these differences from the closest known state ("
                + closest + ") and restart." + missing + unexpected);
    }

    /** A foreign schema may hold private values in defaults or function bodies; names are enough to act on. */
    private static String redact(String line) {
        String shortened = line.startsWith("function ") ? line.substring(0, line.lastIndexOf(") ") + 1) : line;
        return shortened.replaceAll("'(?:[^']|'')*'", "'?'");
    }

    private void baselineAt(int version) {
        log.info("Adopting an unversioned database at version {}", version);
        Flyway.configure(flyway.getConfiguration().getClassLoader())
                .configuration(flyway.getConfiguration())
                .baselineVersion(MigrationVersion.fromVersion(String.valueOf(version)))
                .load()
                .baseline();
    }

    private int latestVersion() {
        return known.states().keySet().stream().filter(state -> state.startsWith("f"))
                .mapToInt(state -> Integer.parseInt(state.substring(1))).max().orElseThrow();
    }

    private static void requirePublicSchema(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("SELECT current_schema()")) {
            row.next();
            if (!"public".equals(row.getString(1))) {
                throw new SchemaUpgradeException("Only the public schema is supported; check the currentSchema "
                        + "of the datasource URL and the search_path of the database user.");
            }
        }
    }

    private static List<HistoryEntry> readHistory(Connection connection) throws SQLException {
        List<HistoryEntry> history = new ArrayList<>();
        try (Statement statement = connection.createStatement()) {
            try (ResultSet exists = statement.executeQuery(
                    "SELECT to_regclass('public.flyway_schema_history') IS NOT NULL")) {
                exists.next();
                if (!exists.getBoolean(1)) {
                    return history;
                }
            }
            try (ResultSet rows = statement.executeQuery("SELECT version, type, success "
                    + "FROM public.flyway_schema_history ORDER BY installed_rank")) {
                while (rows.next()) {
                    history.add(HistoryEntry.of(rows.getString(1), rows.getString(2), rows.getBoolean(3)));
                }
            }
        }
        return history;
    }

    private void underLock(LockedWork work) {
        try (Connection connection = flyway.getConfiguration().getDataSource().getConnection()) {
            acquireLock(connection);
            try {
                work.run(connection);
            } finally {
                advisory(connection, "SELECT pg_advisory_unlock(?)");
            }
        } catch (SQLException exception) {
            throw new SchemaUpgradeException("The schema check could not query the database", exception);
        }
    }

    // Polling keeps a waiting replica clear of the driver's read timeout during a long upgrade.
    private static void acquireLock(Connection connection) throws SQLException {
        long deadline = System.nanoTime() + LOCK_TIMEOUT.toNanos();
        while (!advisory(connection, "SELECT pg_try_advisory_lock(?)")) {
            if (System.nanoTime() > deadline) {
                throw new SchemaUpgradeException("Another instance still holds the schema upgrade lock");
            }
            try {
                Thread.sleep(LOCK_POLL);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SchemaUpgradeException("Interrupted while waiting for the schema upgrade lock", exception);
            }
        }
    }

    private static boolean advisory(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, LOCK_KEY);
            try (ResultSet row = statement.executeQuery()) {
                row.next();
                return row.getBoolean(1);
            }
        }
    }

    @FunctionalInterface
    private interface LockedWork {
        void run(Connection connection) throws SQLException;
    }

    private record HistoryEntry(int version, boolean baseline, boolean success) {

        static HistoryEntry of(String version, String type, boolean success) {
            boolean baseline = "BASELINE".equals(type);
            if (version == null || !version.matches("\\d{1,6}") || !baseline && !"SQL".equals(type)) {
                throw new SchemaUpgradeException("The migration history holds an entry this release does not "
                        + "produce; nothing was changed.");
            }
            return new HistoryEntry(Integer.parseInt(version), baseline, success);
        }
    }
}
