package io.jobcopilot.resumeassistant.infrastructure.cache.config;

import io.jobcopilot.resumeassistant.domain.config.entity.DynamicConfig;
import io.jobcopilot.resumeassistant.domain.config.repository.DynamicConfigRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Dynamic Config Cache Tests")
class DynamicConfigCacheTest {

    private static final String KEY = "chat.compactThreshold";

    private final StubRepository repository = new StubRepository();
    private final AtomicLong now = new AtomicLong();
    private final DynamicConfigCache cache = new DynamicConfigCache(repository, Duration.ofSeconds(30), now::get);

    @Test
    @DisplayName("The configured TTL decides when a cached value expires")
    void configuredTtlIsHonoured() {
        DynamicConfigCache shortLived = new DynamicConfigCache(repository, Duration.ofSeconds(5), now::get);
        repository.values.put(KEY, "80");
        shortLived.get(KEY);
        repository.values.put(KEY, "50");

        now.addAndGet(Duration.ofSeconds(4).toNanos());
        assertThat(shortLived.get(KEY)).contains("80");
        now.addAndGet(Duration.ofSeconds(1).toNanos());
        assertThat(shortLived.get(KEY)).contains("50");
    }

    @Test
    @DisplayName("A non-positive TTL is rejected at startup")
    void rejectsNonPositiveTtl() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new DynamicConfigCache(repository, Duration.ZERO, now::get))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("First read loads the committed value, not a built-in default")
    void firstReadLoadsCommittedValue() {
        repository.values.put(KEY, "50");

        assertThat(cache.get(KEY)).contains("50");
    }

    @Test
    @DisplayName("Unknown key is empty and is looked up again")
    void unknownKeyIsNotCached() {
        assertThat(cache.get(KEY)).isEmpty();
        repository.values.put(KEY, "50");

        assertThat(cache.get(KEY)).contains("50");
    }

    @Test
    @DisplayName("A missed notification is bounded by the TTL even under continuous reads")
    void continuousReadsDoNotExtendTtl() {
        repository.values.put(KEY, "80");
        cache.get(KEY);
        repository.values.put(KEY, "50");

        now.addAndGet(Duration.ofSeconds(29).toNanos());
        assertThat(cache.get(KEY)).contains("80");
        now.addAndGet(Duration.ofSeconds(1).toNanos());
        assertThat(cache.get(KEY)).contains("50");
    }

    @Test
    @DisplayName("Invalidation forces the next read to load the committed value")
    void invalidateReloads() {
        repository.values.put(KEY, "80");
        cache.get(KEY);
        repository.values.put(KEY, "50");

        cache.invalidate(KEY);

        assertThat(cache.get(KEY)).contains("50");
    }

    @Test
    @DisplayName("A load that started before invalidation cannot repopulate the old value")
    void invalidateWinsOverInFlightLoad() throws InterruptedException {
        repository.values.put(KEY, "80");
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        repository.afterRead = () -> {
            loaded.countDown();
            await(release);
        };
        Thread reader = Thread.ofPlatform().start(() -> cache.get(KEY));
        assertThat(loaded.await(5, TimeUnit.SECONDS)).isTrue();
        repository.afterRead = () -> { };
        repository.values.put(KEY, "50");
        Thread invalidator = Thread.ofPlatform().start(() -> cache.invalidate(KEY));
        invalidator.join(200);

        release.countDown();
        reader.join(5_000);
        invalidator.join(5_000);

        assertThat(cache.get(KEY)).contains("50");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static final class StubRepository implements DynamicConfigRepository {
        private final Map<String, String> values = new ConcurrentHashMap<>();
        private volatile Runnable afterRead = () -> { };

        @Override
        public Optional<DynamicConfig> findByKey(String key) {
            String value = values.get(key);
            afterRead.run();
            return Optional.ofNullable(value).map(v -> DynamicConfig.builder().configKey(key).configValue(v).build());
        }

        @Override
        public List<DynamicConfig> findAll() {
            return List.of();
        }

        @Override
        public DynamicConfig save(DynamicConfig config) {
            return config;
        }
    }
}
