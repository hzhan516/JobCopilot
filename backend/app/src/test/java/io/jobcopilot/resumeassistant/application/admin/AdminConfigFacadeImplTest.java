package io.jobcopilot.resumeassistant.application.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminConfigFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.AuditLog;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.config.entity.DynamicConfig;
import io.jobcopilot.resumeassistant.domain.config.repository.DynamicConfigRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(AdminConfigFacadeImplTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@DisplayName("Admin Config Facade Tests")
class AdminConfigFacadeImplTest {

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final String KEY = "chat.compactThreshold";
    private static final String NOTIFICATION = "{\"key\":\"" + KEY + "\"}";

    @Autowired
    private AdminConfigFacade facade;
    @Autowired
    private DynamicConfigRepository configRepository;
    @Autowired
    private AuditLogRepository auditLogRepository;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        when(configRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        givenConfig(KEY, "50", "80", false, false);
    }

    @Test
    @DisplayName("Update notifies the key only, after commit")
    void updateNotifiesKeyOnly() {
        assertThat(facade.updateConfig(KEY, "60", ADMIN_ID).value()).isEqualTo("60");

        verify(redis).convertAndSend("config:changed", NOTIFICATION);
    }

    @Test
    @DisplayName("Reset restores the default and notifies")
    void resetRestoresDefaultAndNotifies() {
        assertThat(facade.resetConfig(KEY, ADMIN_ID).value()).isEqualTo("80");

        verify(redis).convertAndSend("config:changed", NOTIFICATION);
        verify(auditLogRepository).save(any());
    }

    @Test
    @DisplayName("A rolled back change notifies nothing")
    void rollbackNotifiesNothing() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            facade.updateConfig(KEY, "60", ADMIN_ID);
            status.setRollbackOnly();
        });

        verify(redis, never()).convertAndSend(any(), any());
    }

    @Test
    @DisplayName("A publish failure keeps the committed result and is counted")
    void publishFailureIsCounted() {
        doThrow(new RedisConnectionFailureException("redis down"))
                .when(redis).convertAndSend(any(), any());

        assertThat(facade.updateConfig(KEY, "60", ADMIN_ID).value()).isEqualTo("60");

        assertThat(meterRegistry.get("jobcopilot.config.publish.failures").counter().count()).isEqualTo(1);
    }

    @Test
    @DisplayName("Sensitive values are masked in audit details and responses")
    void sensitiveValuesAreMasked() {
        givenConfig("secret.key", "old", "default", true, false);
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);

        assertThat(facade.updateConfig("secret.key", "top-secret", ADMIN_ID).value()).isEqualTo("***");

        verify(auditLogRepository).save(audit.capture());
        assertThat(audit.getValue().getDetails()).doesNotContain("top-secret");
    }

    @Test
    @DisplayName("Read-only and unknown keys are rejected without a notification")
    void rejectsReadOnlyAndUnknownKeys() {
        givenConfig("readonly.key", "v1", "v1", false, true);

        assertThatThrownBy(() -> facade.updateConfig("readonly.key", "v2", ADMIN_ID))
                .hasMessageContaining("read-only");
        assertThatThrownBy(() -> facade.updateConfig("missing.key", "x", ADMIN_ID))
                .hasMessageContaining("Config not found");
        verify(redis, never()).convertAndSend(any(), any());
    }

    @Test
    @DisplayName("Should change nothing when the new or the default value is invalid")
    void rejectsInvalidValuesBeforeAnyEffect() {
        when(configRepository.findByKey("chat.compactThreshold")).thenReturn(Optional.of(DynamicConfig.builder()
                .configKey("chat.compactThreshold").configValue("80").defaultValue("oops")
                .category("ai").valueType("NUMBER").build()));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> facade.updateConfig("chat.compactThreshold", "500", ADMIN_ID))
                .isInstanceOf(io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> facade.resetConfig("chat.compactThreshold", ADMIN_ID))
                .isInstanceOf(io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException.class);

        verify(configRepository, never()).save(any());
        verify(auditLogRepository, never()).save(any());
        verify(redis, never()).convertAndSend(any(), any());
    }

    private void givenConfig(String key, String value, String defaultValue, boolean sensitive, boolean readOnly) {
        when(configRepository.findByKey(key)).thenReturn(Optional.of(DynamicConfig.builder()
                .configKey(key).configValue(value).defaultValue(defaultValue)
                .category("test").valueType("STRING").sensitive(sensitive).readOnly(readOnly).build()));
    }

    @Configuration
    @EnableTransactionManagement
    @Import({AdminConfigFacadeImpl.class, ConfigChangeBroadcaster.class})
    static class Config {
        @Bean
        DynamicConfigRepository configRepository() {
            return mock(DynamicConfigRepository.class);
        }

        @Bean
        AuditLogRepository auditLogRepository() {
            return mock(AuditLogRepository.class);
        }

        @Bean
        StringRedisTemplate redis() {
            return mock(StringRedisTemplate.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

        /** A real manager over a mock connection keeps propagation and commit semantics. */
        @Bean
        PlatformTransactionManager transactionManager() throws SQLException {
            DataSource dataSource = mock(DataSource.class);
            when(dataSource.getConnection()).thenAnswer(call -> mock(Connection.class));
            return new DataSourceTransactionManager(dataSource);
        }
    }
}
