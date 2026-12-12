package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.ConfigItemResponse;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminConfigFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.AuditLog;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.config.entity.DynamicConfig;
import io.jobcopilot.resumeassistant.domain.config.repository.DynamicConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@Transactional
public class AdminConfigFacadeImpl implements AdminConfigFacade {

    private final DynamicConfigRepository configRepository;
    private final AuditLogRepository auditLogRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional(readOnly = true)
    public List<ConfigItemResponse> getAllConfigs() {
        return configRepository.findAll().stream().map(this::toResponse).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigItemResponse getConfig(String key) {
        var cfg = configRepository.findByKey(key)
                .orElseThrow(() -> new IllegalArgumentException("Config not found: " + key));
        return toResponse(cfg);
    }

    @Override
    public ConfigItemResponse updateConfig(String key, String value, UUID adminUserId) {
        var cfg = configRepository.findByKey(key)
                .orElseThrow(() -> new IllegalArgumentException("Config not found: " + key));
        if (cfg.isReadOnly()) throw new IllegalArgumentException("Config is read-only: " + key);
        return apply(cfg, value, "UPDATE_CONFIG", adminUserId);
    }

    @Override
    public ConfigItemResponse resetConfig(String key, UUID adminUserId) {
        var cfg = configRepository.findByKey(key)
                .orElseThrow(() -> new IllegalArgumentException("Config not found: " + key));
        return apply(cfg, cfg.getDefaultValue(), "RESET_CONFIG", adminUserId);
    }

    private ConfigItemResponse apply(DynamicConfig cfg, String value, String action, UUID adminUserId) {
        ConfigValueRules.check(cfg.getConfigKey(), cfg.getValueType(), value);
        cfg.update(value, adminUserId);
        var saved = configRepository.save(cfg);
        audit(adminUserId, action, "config", cfg.getConfigKey(), cfg.isSensitive() ? "***" : value);
        eventPublisher.publishEvent(new ConfigChanged(cfg.getConfigKey()));
        return toResponse(saved);
    }

    private ConfigItemResponse toResponse(DynamicConfig c) {
        var range = ConfigValueRules.rangeOf(c.getConfigKey());
        return ConfigItemResponse.builder()
                .key(c.getConfigKey())
                .value(c.isSensitive() ? "***" : c.getConfigValue())
                .defaultValue(c.isSensitive() ? "***" : c.getDefaultValue())
                .description(c.getDescription()).category(c.getCategory())
                .valueType(c.getValueType()).sensitive(c.isSensitive()).readOnly(c.isReadOnly())
                .updatedBy(c.getUpdatedBy() != null ? c.getUpdatedBy().toString() : null)
                .updatedAt(c.getUpdatedAt())
                // A value stored before these rules is reported, never silently rewritten.
                .valid(ConfigValueRules.isValid(c.getConfigKey(), c.getValueType(), c.getConfigValue()))
                .min(range != null ? range.min() : null)
                .max(range != null ? range.max() : null)
                .options(ConfigValueRules.choicesOf(c.getConfigKey()))
                .build();
    }

    private void audit(UUID adminUserId, String action, String targetType, String targetId, String details) {
        auditLogRepository.save(AuditLog.builder()
                .id(UUID.randomUUID()).adminUserId(adminUserId)
                .action(action).targetType(targetType).targetId(targetId)
                .details(details).createdAt(LocalDateTime.now()).build());
    }
}
