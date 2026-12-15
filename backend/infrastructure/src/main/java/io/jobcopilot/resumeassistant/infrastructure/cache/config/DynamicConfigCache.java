package io.jobcopilot.resumeassistant.infrastructure.cache.config;

import io.jobcopilot.resumeassistant.domain.config.entity.DynamicConfig;
import io.jobcopilot.resumeassistant.domain.config.repository.DynamicConfigRepository;
import io.jobcopilot.resumeassistant.domain.config.service.DynamicConfigReader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-JVM read-through cache over the committed configuration in PostgreSQL.
 *
 * <p>Entries expire a fixed time after loading, so a replica that misses a
 * Redis notification cannot stay stale. Loading happens inside
 * {@link ConcurrentHashMap#compute}, which makes a concurrent
 * {@link #invalidate} wait for the load and then remove its result.</p>
 */
@Component
public class DynamicConfigCache implements DynamicConfigReader {

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final DynamicConfigRepository repository;
    private final Duration ttl;
    private final LongSupplier nanoClock;

    /** @param ttlSeconds how long a replica may serve a value after loading it (APP_CONFIG_CACHE_TTL_SECONDS) */
    @Autowired
    public DynamicConfigCache(DynamicConfigRepository repository,
                              @Value("${app.config.cache-ttl-seconds:30}") long ttlSeconds) {
        this(repository, Duration.ofSeconds(ttlSeconds), System::nanoTime);
    }

    DynamicConfigCache(DynamicConfigRepository repository, Duration ttl, LongSupplier nanoClock) {
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("app.config.cache-ttl-seconds must be positive");
        }
        this.repository = repository;
        this.ttl = ttl;
        this.nanoClock = nanoClock;
    }

    @Override
    public Optional<String> get(String key) {
        Entry entry = entries.compute(key,
                (k, current) -> current != null && !isExpired(current) ? current : load(k));
        return Optional.ofNullable(entry).map(Entry::value);
    }

    public void invalidate(String key) {
        entries.remove(key);
    }

    private boolean isExpired(Entry entry) {
        return nanoClock.getAsLong() - entry.loadedAt() >= ttl.toNanos();
    }

    private Entry load(String key) {
        long loadedAt = nanoClock.getAsLong();
        return repository.findByKey(key)
                .map(DynamicConfig::getConfigValue)
                .map(value -> new Entry(value, loadedAt))
                .orElse(null);
    }

    private record Entry(String value, long loadedAt) {
    }
}
