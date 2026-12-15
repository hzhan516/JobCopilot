package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Config value rules")
class ConfigValueRulesTest {

    private static void refused(String key, String type, String value, String messageKey) {
        assertThatThrownBy(() -> ConfigValueRules.check(key, type, value))
                .as("%s=%s", key, value)
                .isInstanceOfSatisfying(AdminOperationException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo(messageKey));
    }

    @Test
    void refusesAmbiguousBooleans() {
        for (String value : new String[] {"yes", "TRUE", "1", "", " true", null}) {
            refused("feature.chat", "BOOLEAN", value, "admin.config.invalid.boolean");
        }
    }

    @Test
    void refusesUnreadableAndNonFiniteNumbers() {
        for (String value : new String[] {"", "abc", "NaN", "Infinity", "1d", "0x10", null}) {
            refused("some.ratio", "NUMBER", value, "admin.config.invalid.number");
        }
    }

    @Test
    void enforcesIntegerRangesPerKey() {
        for (String value : new String[] {"0", "101", "60.5", "-1", "99999999999999999999"}) {
            refused("chat.compactThreshold", "NUMBER", value, "admin.config.invalid.integer");
        }
        refused("chat.contextWindow", "NUMBER", "0", "admin.config.invalid.integer");
        assertThat(ConfigValueRules.isValid("chat.compactThreshold", "NUMBER", "100")).isTrue();
        assertThat(ConfigValueRules.isValid("captcha.tolerance", "NUMBER", "0")).isTrue();
    }

    @Test
    void enforcesEnumeratedAndTextValues() {
        refused("log.aiServiceLevel", "STRING", "TRACE", "admin.config.invalid.choice");
        refused("log.backendLevel", "STRING", "verbose", "admin.config.invalid.choice");
        refused("llm.textModel", "STRING", "  ", "admin.config.invalid.text");
        assertThat(ConfigValueRules.isValid("log.backendLevel", "STRING", "TRACE")).isTrue();
        assertThat(ConfigValueRules.isValid("free.text", "STRING", "")).isTrue();
    }

    @Test
    void acceptsOnlyCompleteJsonObjectsOrArrays() {
        for (String value : new String[] {"", "1", "\"a\"", "{", "{} x", "null", null}) {
            refused("some.json", "JSON", value, "admin.config.invalid.json");
        }
        assertThat(ConfigValueRules.isValid("some.json", "JSON", "{\"a\":[1]}")).isTrue();
        assertThat(ConfigValueRules.isValid("some.json", "JSON", "[]")).isTrue();
    }

    @Test
    void refusesUnknownTypes() {
        refused("some.key", "DATE", "2026-01-01", "admin.config.invalid.type");
    }

    @Test
    void acceptsEverySeededDefault() throws IOException {
        Pattern row = Pattern.compile("\\('([\\w.]+)', '([^']*)', '([^']*)',.*'(BOOLEAN|NUMBER|STRING|JSON)'\\)");
        int seen = 0;
        for (String file : new String[] {"V26__dynamic_config.sql", "V27__chat_context_compaction.sql"}) {
            Matcher m = row.matcher(Files.readString(
                    Path.of("src/main/resources/db/migration", file), StandardCharsets.UTF_8));
            while (m.find()) {
                String value = m.group(3).replace("\"", "");
                assertThat(ConfigValueRules.isValid(m.group(1), m.group(4), value)).as(m.group(1)).isTrue();
                seen++;
            }
        }
        assertThat(seen).isEqualTo(18);
    }
}
