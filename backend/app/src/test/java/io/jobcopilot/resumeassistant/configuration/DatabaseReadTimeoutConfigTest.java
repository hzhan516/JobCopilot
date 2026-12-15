package io.jobcopilot.resumeassistant.configuration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/** A frozen database never answers, so only a driver read timeout releases a query already in flight. */
class DatabaseReadTimeoutConfigTest {

    /** Matches the longest transaction timeout; nothing legitimate runs a single statement longer. */
    private static final int READ_TIMEOUT_SECONDS = 30;

    private static Object property(String resource, String name) throws IOException {
        return new YamlPropertySourceLoader().load(resource, new ClassPathResource(resource)).stream()
                .map(source -> source.getProperty(name))
                .filter(value -> value != null)
                .findFirst()
                .orElse(null);
    }

    @Test
    @DisplayName("Pooled connections give up on a silent database")
    void pooledConnectionsHaveAReadTimeout() throws IOException {
        assertThat(property("application.yml", "spring.datasource.hikari.data-source-properties.socketTimeout"))
                .isEqualTo(READ_TIMEOUT_SECONDS);
    }

    @Test
    @DisplayName("Migrations in every profile are not cut off by the pool's read timeout")
    void migrationsUseTheirOwnConnection() throws IOException {
        assertThat(property("application.yml", "spring.flyway.url")).isEqualTo("${spring.datasource.url}");
        assertThat(property("application.yml", "spring.flyway.user")).isEqualTo("${spring.datasource.username}");
        assertThat(property("application.yml", "spring.flyway.password"))
                .isEqualTo("${spring.datasource.password}");
        assertThat(property("application-prod.yml", "spring.flyway.url")).isNull();
        assertThat(property("application-dev.yml", "spring.flyway.url")).isNull();
    }
}
