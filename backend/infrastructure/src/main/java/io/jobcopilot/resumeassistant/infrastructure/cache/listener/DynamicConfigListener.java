package io.jobcopilot.resumeassistant.infrastructure.cache.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.infrastructure.cache.config.DynamicConfigCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Invalidates the local cache entry named by a {@code config:changed} notification.
 * The next read loads the committed value; the message never carries the value.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DynamicConfigListener implements MessageListener {

    private final DynamicConfigCache cache;
    private final ObjectMapper objectMapper;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        log.info("Received config change notification: {}", body);
        try {
            ConfigChangedEvent event = objectMapper.readValue(body, ConfigChangedEvent.class);
            if (event.key() == null || event.key().isBlank()) {
                log.warn("Config change event has no key, ignoring");
                return;
            }
            cache.invalidate(event.key());
        } catch (Exception e) {
            log.error("Failed to process config change message: {}", body, e);
        }
    }

    /**
     * 配置变更事件 / Config change event payload.
     */
    public record ConfigChangedEvent(String key) {
    }
}
