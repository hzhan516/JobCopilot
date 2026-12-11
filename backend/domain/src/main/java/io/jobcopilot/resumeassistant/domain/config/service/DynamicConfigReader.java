package io.jobcopilot.resumeassistant.domain.config.service;

import java.util.Optional;

/** Read port for runtime configuration values that may be served from a bounded cache. */
public interface DynamicConfigReader {
    Optional<String> get(String key);
}
