package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminConfigFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Admin Config Persistence Integration Tests")
class AdminConfigPersistenceIntegrationTest extends AbstractIntegrationTest {

    private static final String KEY = "log.backendLevel";

    @Autowired
    private AdminConfigFacade facade;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM dynamic_config");
        jdbcTemplate.update("INSERT INTO dynamic_config (config_key, config_value, default_value, category, "
                + "value_type, is_sensitive, is_readonly) VALUES (?, '\"INFO\"', '\"INFO\"', 'logging', "
                + "'STRING', false, false)", KEY);
    }

    @Test
    @DisplayName("Update and reset persist text values into jsonb columns with an audit trail")
    void updateAndResetPersist() {
        UUID admin = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, email) VALUES (?, ?)", admin, admin + "@example.com");
        assertThat(facade.getConfig(KEY).value()).isEqualTo("INFO");

        facade.updateConfig(KEY, "DEBUG", admin);
        assertThat(facade.getConfig(KEY).value()).isEqualTo("DEBUG");
        facade.resetConfig(KEY, admin);

        assertThat(facade.getConfig(KEY).value()).isEqualTo("INFO");
        assertThat(jdbcTemplate.queryForList(
                "SELECT details #>> '{}' FROM admin_audit_log WHERE admin_user_id = ? ORDER BY created_at",
                String.class, admin)).containsExactly("DEBUG", "INFO");
    }
}
