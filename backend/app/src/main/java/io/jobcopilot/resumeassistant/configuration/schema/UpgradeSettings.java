package io.jobcopilot.resumeassistant.configuration.schema;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.Profiles;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Rejects settings that would skip or falsify the upgrade, before any bean touches the database.
 * With the development profile a disabled Flyway becomes a read-only check of the schema.
 */
public class UpgradeSettings implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    static final String VERIFY_ONLY = "app.schema.verify-only";
    private static final String ENABLED = "spring.flyway.enabled";
    /** Overrides that would stop short of the newest version or look at another history or schema. */
    private static final List<String> REDIRECTING = List.of("spring.flyway.target", "spring.flyway.table",
            "spring.flyway.schemas", "spring.flyway.default-schema", "SPRING_FLYWAY_LOCATIONS");

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        ConfigurableEnvironment environment = event.getEnvironment();
        require(environment);
        if (environment.acceptsProfiles(Profiles.of("dev")) && disabled(environment)) {
            environment.getPropertySources().addFirst(new MapPropertySource("schemaVerification",
                    Map.of(ENABLED, "true", VERIFY_ONLY, "true")));
        }
    }

    static void require(Environment environment) {
        List<String> problems = new ArrayList<>();
        if ("true".equalsIgnoreCase(environment.getProperty("FLYWAY_BASELINE_ON_MIGRATE"))
                || "true".equalsIgnoreCase(environment.getProperty("spring.flyway.baseline-on-migrate"))) {
            problems.add("remove FLYWAY_BASELINE_ON_MIGRATE / SPRING_FLYWAY_BASELINE_ON_MIGRATE: "
                    + "existing databases are now recognized from their schema");
        }
        if (set(environment, "FLYWAY_BASELINE_VERSION") || set(environment, "spring.flyway.baseline-version")) {
            problems.add("remove FLYWAY_BASELINE_VERSION / SPRING_FLYWAY_BASELINE_VERSION: "
                    + "a forced baseline skips required migrations");
        }
        REDIRECTING.stream().filter(key -> set(environment, key)).forEach(key ->
                problems.add("remove " + key + ": the upgrade always applies every migration to the public schema"));
        if (environment.acceptsProfiles(Profiles.of("prod")) && disabled(environment)) {
            problems.add("remove SPRING_FLYWAY_ENABLED=false: the prod profile must upgrade the database");
        }
        if (!problems.isEmpty()) {
            throw new SchemaUpgradeException("Unsafe database upgrade settings; nothing was changed: "
                    + String.join("; ", problems));
        }
    }

    private static boolean disabled(Environment environment) {
        return "false".equalsIgnoreCase(environment.getProperty(ENABLED));
    }

    private static boolean set(Environment environment, String key) {
        String value = environment.getProperty(key);
        return value != null && !value.isBlank();
    }
}
