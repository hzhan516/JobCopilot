package io.jobcopilot.resumeassistant.configuration.schema;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The schema states an upgrade may start from, loaded from {@code db/schema/known-states.txt}.
 * <ul>
 *   <li>{@code f<N>}: built by the migrations up to version N.</li>
 *   <li>{@code b<N>}: built from the init.sql that predates the admin tables, then brought to version N.
 *       {@code b32} equals the init.sql that was current before V33.</li>
 * </ul>
 * {@code FlywayMigrationCompatibilityTest} regenerates these from the real sources and fails on drift,
 * so a new migration needs a regenerated file.
 */
record KnownSchemas(Map<String, Set<String>> states) {

    private static final String RESOURCE = "db/schema/known-states.txt";

    static KnownSchemas load() {
        try (InputStream input = KnownSchemas.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing resource " + RESOURCE);
            }
            return parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static KnownSchemas parse(String text) {
        Map<String, Set<String>> states = new HashMap<>();
        text.lines().filter(line -> !line.startsWith("#") && !line.isBlank()).forEach(line -> {
            int tab = line.indexOf('\t');
            for (String range : line.substring(0, tab).split(",")) {
                String family = range.substring(0, 1);
                String[] bounds = range.substring(1).split("-");
                int last = Integer.parseInt(bounds[bounds.length - 1]);
                for (int version = Integer.parseInt(bounds[0]); version <= last; version++) {
                    states.computeIfAbsent(family + version, key -> new TreeSet<>()).add(line.substring(tab + 1));
                }
            }
        });
        return new KnownSchemas(states);
    }

    boolean matches(String state, Set<String> actual) {
        return actual.equals(states.get(state));
    }

    /** The known state differing in the fewest lines, to make a refusal actionable. */
    String closest(Set<String> actual) {
        return states.keySet().stream().min((left, right) -> {
            int byDistance = Integer.compare(distance(left, actual), distance(right, actual));
            return byDistance != 0 ? byDistance : left.compareTo(right);
        }).orElseThrow();
    }

    private int distance(String state, Set<String> actual) {
        Set<String> expected = states.get(state);
        long missing = expected.stream().filter(line -> !actual.contains(line)).count();
        long unexpected = actual.stream().filter(line -> !expected.contains(line)).count();
        return (int) (missing + unexpected);
    }
}
