package io.jobcopilot.resumeassistant.domain.admin.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@DisplayName("Operational Error Tests")
class OperationalErrorTest {

    private static OperationalError of(String code, String summary) {
        return OperationalError.of(OperationalError.Source.JOB, code, "c1", "a1", summary, LocalDateTime.now());
    }

    @Test
    @DisplayName("Summary drops credentials, query strings and email addresses")
    void redactsSensitiveFragments() {
        String summary = of("X", "GET https://user:pw@host/p?token=abc failed: Authorization: Bearer abc.def "
                + "api_key=sk-12345678901 password: hunter2 for someone@example.com").summary();

        assertThat(summary).contains("https://", "host/p", "failed")
                .doesNotContain("user:pw", "token=abc", "abc.def", "sk-12345678901", "hunter2", "someone@example.com");
    }

    @Test
    @DisplayName("Summary and code are single-line and bounded")
    void boundsFields() {
        OperationalError error = of("bad code\n" + "x".repeat(100), "line1\nline2 " + "y".repeat(500));

        assertThat(error.summary()).doesNotContain("\n").hasSize(200);
        assertThat(error.errorCode()).startsWith("bad_code_").hasSize(64);
    }

    @Test
    @DisplayName("Missing values fall back to explicit placeholders")
    void handlesMissingValues() {
        OperationalError error = of(null, null);

        assertThat(error.errorCode()).isEqualTo("UNKNOWN");
        assertThat(error.summary()).isEmpty();
    }
    @Test
    @DisplayName("Quoted JSON credentials are redacted")
    void redactsJsonCredentials() {
        assertThat(of("X", "{\"api_key\": \"abc123secret\", 'password':'hunter2'}").summary())
                .doesNotContain("abc123secret", "hunter2");
    }

    @Test
    @DisplayName("A very large raw message is cut before pattern matching")
    void boundsWorkOnLargeInput() {
        assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> of("X", "a".repeat(500_000)));
    }

    @Test
    @DisplayName("Prefixed key names and Basic authorization are redacted")
    void redactsPrefixedKeysAndBasicAuth() {
        assertThat(of("X", "POSTGRES_PASSWORD=pgpass1 client_secret: cs12345 Authorization: Basic dXNlcjpwYXNz")
                .summary()).doesNotContain("pgpass1", "cs12345", "dXNlcjpwYXNz");
    }

    @Test
    @DisplayName("Secret and access key names are redacted")
    void redactsKeyNames() {
        assertThat(of("X", "MINIO_SECRET_KEY=mk111 MINIO_ACCESS_KEY=ak222 AWS_SECRET_ACCESS_KEY=aw333 secret_key: sk444")
                .summary()).doesNotContain("mk111", "ak222", "aw333", "sk444");
    }

}
