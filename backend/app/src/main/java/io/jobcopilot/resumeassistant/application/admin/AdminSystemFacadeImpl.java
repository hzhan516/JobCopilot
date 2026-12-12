package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.ComponentHealthResponse;
import io.jobcopilot.resumeassistant.api.admin.dto.SystemStatsResponse;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminSystemFacade;
import io.jobcopilot.resumeassistant.api.version.dto.VersionResponse;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.tracking.repository.ApplicationTrackingRepository;
import io.jobcopilot.resumeassistant.domain.admin.repository.AiUsageRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@Component
@RequiredArgsConstructor
@Transactional(readOnly = true)
@Slf4j
public class AdminSystemFacadeImpl implements AdminSystemFacade {

    private static final String MINIO_READY = "ready";
    private static final String MINIO_UNAVAILABLE = "unavailable";
    private static final String MINIO_UNKNOWN = "unknown";
    // Client timeouts differ per dependency (up to 60 s); the page needs an answer well before its own.
    private static final Duration PROBE_DEADLINE = Duration.ofSeconds(5);

    private final UserRepository userRepository;
    private final ResumeGroupRepository resumeGroupRepository;
    private final JobRepository jobRepository;
    private final ConversationRepository conversationRepository;
    private final ApplicationTrackingRepository applicationTrackingRepository;
    private final AiUsageRepository aiUsageRepository;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate stringRedisTemplate;
    private final RabbitTemplate rabbitTemplate;
    private final RestTemplate restTemplate;

    @Value("${ai.service.base-url}")
    private String aiServiceUrl;

    @Value("${app.version:dev}")
    private String version;

    @Override
    public SystemStatsResponse getStats() {
        return SystemStatsResponse.builder()
                .userCount(userRepository.count())
                .resumeCount(resumeGroupRepository.count())
                .jobCount(jobRepository.count())
                .conversationCount(conversationRepository.count())
                .aiCallCount(aiUsageRepository.countAiRequests())
                .applicationCount(applicationTrackingRepository.count())
                .build();
    }

    // Remote probes must not hold a database connection.
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ComponentHealthResponse getHealth() {
        CompletableFuture<String> minio = probe("MinIO", this::checkMinio, MINIO_UNKNOWN);
        CompletableFuture<Boolean> postgres = probe("PostgreSQL", this::checkPostgres, false);
        CompletableFuture<Boolean> redis = probe("Redis", this::checkRedis, false);
        CompletableFuture<Boolean> rabbitmq = probe("RabbitMQ", this::checkRabbitMq, false);
        CompletableFuture<Boolean> aiService = probe("AI service", this::checkAiService, false);
        String minioStatus = minio.join();
        return ComponentHealthResponse.builder()
                .postgres(postgres.join())
                .redis(redis.join())
                .rabbitmq(rabbitmq.join())
                .aiService(aiService.join())
                .minio(MINIO_READY.equals(minioStatus))
                .minioStatus(minioStatus)
                .build();
    }

    // ponytail: a hung probe keeps its virtual thread until the client's own timeout ends it.
    private <T> CompletableFuture<T> probe(String component, Supplier<T> check, T onFailure) {
        return CompletableFuture.supplyAsync(check, Thread::startVirtualThread)
                .orTimeout(PROBE_DEADLINE.toMillis(), TimeUnit.MILLISECONDS)
                .exceptionally(e -> {
                    log.warn("{} health check gave no answer", component, e);
                    return onFailure;
                });
    }

    @Override
    public VersionResponse getVersion() {
        return new VersionResponse(version, "backend");
    }

    private boolean checkPostgres() {
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return true;
        } catch (Exception e) {
            log.warn("PostgreSQL health check failed", e);
            return false;
        }
    }

    private boolean checkRedis() {
        try {
            return "PONG".equals(stringRedisTemplate.getConnectionFactory()
                    .getConnection().ping());
        } catch (Exception e) {
            log.warn("Redis health check failed", e);
            return false;
        }
    }

    private boolean checkRabbitMq() {
        try {
            rabbitTemplate.execute(channel -> {
                channel.basicQos(0);
                return null;
            });
            return true;
        } catch (Exception e) {
            log.warn("RabbitMQ health check failed", e);
            return false;
        }
    }

    private boolean checkAiService() {
        try {
            ResponseEntity<String> resp = restTemplate.getForEntity(
                    aiServiceUrl + "/health", String.class);
            return resp.getStatusCode().is2xxSuccessful();
        } catch (Exception e) {
            log.warn("AI service health check failed", e);
            return false;
        }
    }

    private String checkMinio() {
        try {
            MinioProbe probe = restTemplate.getForObject(aiServiceUrl + "/admin/minio-health", MinioProbe.class);
            if (probe != null && (MINIO_READY.equals(probe.status()) || MINIO_UNAVAILABLE.equals(probe.status()))) {
                return probe.status();
            }
            log.warn("MinIO probe returned an unexpected answer");
        } catch (RestClientException e) {
            log.warn("MinIO probe unreachable through the AI service", e);
        }
        return MINIO_UNKNOWN;
    }

    private record MinioProbe(String status) {
    }
}
