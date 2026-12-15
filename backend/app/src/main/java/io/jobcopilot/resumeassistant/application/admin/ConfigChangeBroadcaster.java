package io.jobcopilot.resumeassistant.application.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

/** Tells every replica to drop a cached key once the change is committed. */
@Slf4j
@Component
class ConfigChangeBroadcaster {

    private static final String CHANNEL = "config:changed";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final Counter publishFailures;

    ConfigChangeBroadcaster(StringRedisTemplate redis, ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.publishFailures = meterRegistry.counter("jobcopilot.config.publish.failures");
    }

    /** The commit already happened, so a failure is reported instead of propagated. */
    @TransactionalEventListener
    public void onConfigChanged(ConfigChanged event) {
        try {
            redis.convertAndSend(CHANNEL, objectMapper.writeValueAsString(Map.of("key", event.key())));
            log.info("Published config change: key={}", event.key());
        } catch (DataAccessException | JsonProcessingException e) {
            publishFailures.increment();
            log.error("Config change propagation failed; replicas converge on cache expiry: key={}",
                    event.key(), e);
        }
    }
}
