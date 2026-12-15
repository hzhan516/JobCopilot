package io.jobcopilot.resumeassistant.integration;

import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import io.jobcopilot.resumeassistant.application.conversation.scheduler.AiReplyTimeoutScheduler;
import io.jobcopilot.resumeassistant.infrastructure.messaging.config.RabbitMqConfig;
import io.jobcopilot.resumeassistant.domain.embedding.port.VectorEmbeddingPort;
import io.jobcopilot.resumeassistant.api.embedding.facade.VectorFacade;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.AiResultEvent;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.ConversationCompactCommand;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.ConversationRequestCommand;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.JobParseCommand;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.JobRankCommand;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.ResumeParseCommand;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.UserFeedbackCommand;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.util.ReflectionTestUtils;
import io.jobcopilot.resumeassistant.api.user.service.TokenService;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.entity.UserCredential;
import io.jobcopilot.resumeassistant.domain.user.entity.UserProfile;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserProfileRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.RabbitMQContainer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

@DisplayName("Durable account purge over HTTP, database, broker and storage")
class AccountPurgeIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Synthetic-pass-1";
    private static final String INTERNAL_KEY = "synthetic-internal-key";
    private static final String CONVERSATION_QUEUE = "ai.queue.conversation";
    private static final String DEAD_LETTER_QUEUE = "ai.dlq.queue";

    private static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3-management-alpine");
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static final HttpServer AI_STUB;
    private static final List<String> FEEDBACK_PURGES = new CopyOnWriteArrayList<>();
    private static final Path STORAGE;

    static {
        configureContainerRuntime();
        RABBIT.start();
        REDIS.start();
        try {
            STORAGE = Files.createTempDirectory("purge-storage");
            AI_STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        AI_STUB.createContext("/", exchange -> {
            FEEDBACK_PURGES.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        AI_STUB.start();
    }

    @DynamicPropertySource
    static void purgeEnvironment(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        registry.add("spring.rabbitmq.publisher-confirm-type", () -> "correlated");
        registry.add("spring.rabbitmq.publisher-returns", () -> "true");
        registry.add("app.account-purge.enabled", () -> "true");
        registry.add("app.account-purge.poll-interval-ms", () -> "200");
        registry.add("app.account-purge.retry-base", () -> "PT0.2S");
        registry.add("app.account-purge.uncertain-after", () -> "PT2S");
        registry.add("app.internal-api-key", () -> INTERNAL_KEY);
        registry.add("app.outbox.relay-interval-ms", () -> "200");
        registry.add("app.outbox.stale-processing-seconds", () -> "1");
        registry.add("ai.service.base-url", () -> "http://127.0.0.1:" + AI_STUB.getAddress().getPort());
        registry.add("storage.local.base-path", STORAGE::toString);
    }

    @Autowired private TestRestTemplate rest;
    @Autowired private TokenService tokens;
    @Autowired private UserRepository users;
    @Autowired private UserCredentialRepository credentials;
    @Autowired private UserProfileRepository profiles;
    @Autowired private PasswordEncoder encoder;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ApplicationContext context;
    @Autowired private ObjectMapper mapper;
    @Autowired private AccountPurgeRepository purges;
    @MockitoSpyBean private RabbitTemplate rabbit;
    @MockitoSpyBean private FileStorageService storage;
    @MockitoSpyBean private UserDataPurger purger;
    @MockitoSpyBean private AuditLogRepository audit;
    @MockitoSpyBean private VectorEmbeddingPort embeddings;

    private User admin;
    private User member;
    private User bystander;

    @BeforeEach
    void createAccounts() {
        admin = account(UserRole.ADMIN);
        member = account(UserRole.JOB_SEEKER);
        bystander = account(UserRole.JOB_SEEKER);
    }

    @Test
    @DisplayName("Self deletion is accepted once, restricts the account at once and finishes with private progress")
    void selfDeletionPurgesTheAccount() {
        var pair = tokens.generateTokenPair(member.getId().toString(), "JOB_SEEKER");
        seedContent(member);
        seedContent(bystander);

        ResponseEntity<String> accepted = selfDelete(pair.getAccessToken(), member.getEmail(), null);

        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(accepted.getHeaders().getCacheControl()).contains("no-store");
        String cookie = progressCookie(accepted);
        assertThat(accepted.getHeaders().get(HttpHeaders.SET_COOKIE))
                .anySatisfy(value -> assertThat(value).startsWith("purgeProgress=").contains("HttpOnly", "Secure",
                        "SameSite=Strict", "Path=/api/v1/profile/account"))
                .anySatisfy(value -> assertThat(value).startsWith("refreshToken=;"));
        assertThat(get("/v1/profile", pair.getAccessToken()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.postForEntity("/v1/auth/refresh", Map.of("refreshToken", pair.getRefreshToken()),
                String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(selfDelete(pair.getAccessToken(), member.getEmail(), cookie).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        await(() -> "PURGED".equals(progressState(cookie)));

        assertRemoved(member);
        assertKept(bystander);
        assertThat(auditCount(member, "PURGE_USER")).isEqualTo(1);
        assertThat(FEEDBACK_PURGES).contains("DELETE /admin/feedback-samples/" + member.getId());
    }

    @Test
    @DisplayName("Progress needs the secret of that task, and a lost response does not lose it")
    void progressIsPrivate() {
        String memberToken = token(member, "JOB_SEEKER");
        ResponseEntity<String> ticket = exchange(HttpMethod.POST, "/v1/profile/account/progress-ticket",
                memberToken, null, null);
        String cookie = progressCookie(ticket);
        assertThat(progress(cookie).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        selfDelete(memberToken, member.getEmail(), cookie);

        assertThat(progress(cookie).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(progress(cookie).getBody()).doesNotContain(member.getEmail(), member.getId().toString());
        assertThat(progress(null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(progress("purgeProgress=guessed-" + member.getId()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        jdbc.update("UPDATE account_purge SET progress_expires_at = now() - interval '1 minute' WHERE user_id = ?",
                member.getId().toString());
        assertThat(progress(cookie).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("An admin purge needs the current intent and the admin's password, and is accepted once")
    void adminPurgeIsAcceptedOnce() {
        String adminToken = token(admin, "ADMIN");
        softDelete(member, adminToken);
        long stale = version(member);
        adminPost(member, "restore", adminToken, Map.of("password", PASSWORD, "expectedVersion", stale));
        softDelete(member, adminToken);

        assertThat(purge(member, adminToken, PASSWORD, stale).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(purge(member, adminToken, "wrong-password", version(member)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tasks(member)).isZero();

        String hold = grantWork(member);
        assertThat(purge(member, adminToken, PASSWORD, version(member)).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(purge(member, adminToken, PASSWORD, version(member)).getStatusCode())
                .isEqualTo(HttpStatus.ACCEPTED);
        assertThat(adminPost(member, "restore", adminToken,
                Map.of("password", PASSWORD, "expectedVersion", version(member))).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(tasks(member)).isEqualTo(1);
        assertThat(auditCount(member, "PURGE_USER")).isEqualTo(1);
        assertThat(get("/api/admin/v1/purges", adminToken).getBody()).contains(member.getId().toString())
                .doesNotContain(member.getEmail());

        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
        assertRemoved(member);
    }

    @Test
    @DisplayName("A demoted administrator can neither request a purge nor read its status")
    void demotedAdminIsRefused() {
        String adminToken = token(admin, "ADMIN");
        softDelete(member, adminToken);
        long seen = version(member);
        jdbc.update("UPDATE users SET role = 'JOB_SEEKER' WHERE id = ?", admin.getId());

        assertThat(purge(member, adminToken, PASSWORD, seen).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/admin/v1/purges", adminToken).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(tasks(member)).isZero();
    }

    @Test
    @DisplayName("After acceptance no path can write data for the account, while others keep working")
    void writesAfterAcceptanceAreRejected() {
        seedContent(member);
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);
        String id = member.getId().toString();

        assertThatThrownBy(() -> insertJob(member)).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("account_purge_restricted");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO messages (id, conversation_id, role, content, sequence) "
                + "VALUES (?, ?, 'ASSISTANT', 'late', 9)", UUID.randomUUID().toString(), conversationId(id)))
                .hasMessageContaining("account_purge_restricted");
        assertThatThrownBy(() -> insertOutbox(member)).hasMessageContaining("account_purge_restricted");
        assertThatThrownBy(() -> jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", member.getId()))
                .hasMessageContaining("account_purge_restricted");
        insertJob(bystander);
        insertOutbox(bystander);
        releaseWork(hold);
    }

    @Test
    @DisplayName("A consumer is told to stop once the purge is accepted, and the purge waits for it to finish")
    void consumerWorkHoldsThePurge() {
        assertThat(work(HttpMethod.POST, "/internal/ai/work", "wrong-key",
                Map.of("userId", member.getId().toString())).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        seedContent(member);
        String resumeId = jdbc.queryForObject("SELECT v.id::text FROM resume_versions v JOIN resume_groups g "
                + "ON g.id = v.group_id WHERE g.user_id = ?", String.class, member.getId());
        assertThat(granted(Map.of("resumeId", resumeId, "userId", bystander.getId().toString()))).isFalse();
        assertThat(granted(Map.of("jobId", UUID.randomUUID().toString()))).isFalse();
        String hold = JsonPath.read(work(HttpMethod.POST, "/internal/ai/work", INTERNAL_KEY,
                Map.of("resumeId", resumeId)).getBody(), "$.data.workId");

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        assertThat(work(HttpMethod.GET, "/internal/ai/work/" + hold, INTERNAL_KEY, null).getBody())
                .contains("\"active\":false");
        assertThat(granted(Map.of("userId", member.getId().toString()))).isFalse();
        assertThat(granted(Map.of("userId", bystander.getId().toString()))).isTrue();
        await(() -> "NEEDS_VERIFICATION".equals(state(member)));
        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
    }

    @Test
    @DisplayName("A sender paused after its permit blocks completion even once its claim was recovered")
    void pausedSenderBlocksCompletion() throws Exception {
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        String id = member.getId().toString();
        doAnswer(call -> {
            Object payload = call.getArgument(2);
            if (payload.toString().contains(id) && paused.getCount() > 0) {
                paused.countDown();
                resume.await(60, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(rabbit).convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        insertOutbox(member);
        assertThat(paused.await(30, TimeUnit.SECONDS)).isTrue();

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        await(() -> "NEEDS_VERIFICATION".equals(state(member)));
        Thread.sleep(2_000);
        assertThat(state(member)).isNotEqualTo("PURGED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account_work WHERE user_id = ?", Long.class, id))
                .isEqualTo(1);
        // Another replica recovers the stale claim; the old sender still holds its in-memory copy.
        String message = jdbc.queryForObject("SELECT id FROM outbox_message WHERE owner_user_id = ?", String.class, id);
        ReflectionTestUtils.invokeMethod(context.getBean("outboxRelayTransactionService"), "recoverStale", message,
                LocalDateTime.now());
        Thread.sleep(1_000);
        assertThat(jdbc.queryForObject("SELECT status FROM outbox_message WHERE id = ?", String.class, message))
                .isNotEqualTo("PROCESSING");
        assertThat(state(member)).isNotEqualTo("PURGED");

        resume.countDown();
        await(() -> "PURGED".equals(state(member)));
        Thread.sleep(1_000);
        assertThat(ownersIn(CONVERSATION_QUEUE)).doesNotContain(id);
    }

    @Test
    @DisplayName("An unknown send outcome waits for an operator's evidence")
    void unknownSendOutcomeNeedsVerification() {
        String id = member.getId().toString();
        doAnswer(call -> {
            call.callRealMethod();
            Object payload = call.getArgument(2);
            if (payload.toString().contains(id)) {
                throw new IllegalStateException("synthetic lost confirmation");
            }
            return null;
        }).when(rabbit).convertAndSend(anyString(), anyString(), any(Object.class), any(CorrelationData.class));
        insertOutbox(member);
        await(() -> jdbc.queryForObject("SELECT count(*) FROM account_work WHERE user_id = ? AND state = "
                + "'UNCERTAIN'", Long.class, id) > 0);
        String adminToken = token(admin, "ADMIN");

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        await(() -> "NEEDS_VERIFICATION".equals(state(member)));
        String verify = "/api/admin/v1/purges/" + id + "/verify";
        assertThat(exchange(HttpMethod.POST, verify, adminToken,
                Map.of("password", "wrong-password", "evidence", "relay restarted"), null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(state(member)).isEqualTo("NEEDS_VERIFICATION");
        assertThat(exchange(HttpMethod.POST, verify, adminToken,
                Map.of("password", PASSWORD, "evidence", "relay process restarted"), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        await(() -> "PURGED".equals(state(member)));
        assertThat(auditCount(member, "VERIFY_PURGE")).isEqualTo(1);
    }

    @Test
    @DisplayName("Queued and dead-lettered copies of the account are removed, those of others stay")
    void brokerCopiesAreRemovedByOwner() {
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);
        for (User user : List.of(member, bystander)) {
            rabbit.send("", DEAD_LETTER_QUEUE, new org.springframework.amqp.core.Message(
                    payload(user).getBytes(StandardCharsets.UTF_8)));
        }
        await(() -> ownersIn(DEAD_LETTER_QUEUE).contains(member.getId().toString()));

        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));

        assertThat(ownersIn(DEAD_LETTER_QUEUE)).contains(bystander.getId().toString())
                .doesNotContain(member.getId().toString());
    }

    @Test
    @DisplayName("Every stored file is removed, including unsent attachments and old dated resume paths")
    void allFilesAreRemoved() throws IOException {
        String memberToken = token(member, "JOB_SEEKER");
        String conversation = seedContent(member);
        String other = seedContent(bystander);
        for (int i = 0; i < 4; i++) {
            upload(memberToken, conversation, "note.txt");
        }
        upload(token(bystander, "JOB_SEEKER"), other, "note.txt");
        Path legacy = STORAGE.resolve("resumes/2020/01/02/legacy-" + member.getId() + "_cv.txt");
        Files.createDirectories(legacy.getParent());
        Files.writeString(legacy, "synthetic");
        jdbc.update("UPDATE resume_versions SET storage_path = ? WHERE group_id IN "
                        + "(SELECT id FROM resume_groups WHERE user_id = ?)",
                legacy.getFileName().toString(), member.getId());
        assertThat(filesContaining(conversation)).hasSize(4);
        Path locked = filesContaining(conversation).getFirst().getParent();
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));

        selfDelete(memberToken, member.getEmail(), null);

        await(() -> jdbc.queryForObject("SELECT attempts FROM account_purge WHERE user_id = ?", Integer.class,
                member.getId().toString()) > 0);
        assertThat(state(member)).isNotEqualTo("PURGED");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        await(() -> "PURGED".equals(state(member)));
        assertThat(filesContaining(conversation)).isEmpty();
        assertThat(legacy).doesNotExist();
        assertThat(filesContaining(other)).hasSize(1);
    }

    @Test
    @DisplayName("A sender of the previous release cannot claim a message")
    void oldSendersCannotClaim() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO outbox_message (id, exchange, routing_key, payload, "
                + "status) VALUES (?, 'x', 'y', '{}', 'PROCESSING')", UUID.randomUUID().toString()))
                .hasMessageContaining("chk_outbox_claim");
    }

    @Test
    @DisplayName("A replica of the previous release holding its relay lock does not stop this one from sending")
    void previousReleaseRelayLockDoesNotBlockSending() {
        // The key the previous release takes; it can no longer claim anything, but it still locks every cycle.
        context.getBean(StringRedisTemplate.class).opsForValue()
                .set("job-lock:ra:shedlock:OutboxRelay", "previous-release", Duration.ofMinutes(1));

        insertOutbox(member);

        await(() -> jdbc.queryForObject("SELECT count(*) FROM outbox_message WHERE owner_user_id = ? "
                + "AND status = 'SENT'", Long.class, member.getId().toString()) == 1);
    }

    @Test
    @DisplayName("No account is reported removed while another process is going through the queues")
    void concurrentQueueSweepHoldsThePurge() throws Exception {
        var factory = ((CachingConnectionFactory) context.getBean(ConnectionFactory.class))
                .getRabbitConnectionFactory();
        try (var otherReplica = factory.newConnection()) {
            // Whoever sweeps holds unacknowledged messages that nobody else can see.
            otherReplica.createChannel().queueDeclare("purge.queue-sweep", false, true, true, null);
            selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

            await(() -> "RETRY_WAIT".equals(state(member)));
            assertThat(jdbc.queryForObject("SELECT attempts FROM account_purge WHERE user_id = ?", Integer.class,
                    member.getId().toString())).isZero();
        }
        await(() -> "PURGED".equals(state(member)));
    }

    @Test
    @DisplayName("A purge that is waiting does not stop other users' AI replies from timing out")
    void pendingPurgeDoesNotBlockReplyTimeouts() {
        String mine = seedContent(member);
        String theirs = seedContent(bystander);
        jdbc.update("UPDATE conversations SET ai_reply_status = 'PENDING', ai_reply_request_id = id, "
                + "ai_reply_started_at = now() - interval '1 hour', ai_reply_user_message_sequence = 1 "
                + "WHERE id IN (?, ?)", mine, theirs);
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        await(() -> {
            context.getBean(AiReplyTimeoutScheduler.class).timeoutExpiredReplies();
            return "TIMED_OUT".equals(jdbc.queryForObject(
                    "SELECT ai_reply_status FROM conversations WHERE id = ?", String.class, theirs));
        });
        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
    }

    @Test
    @DisplayName("An embedding call in flight holds the purge, and none starts afterwards")
    void embeddingInFlightHoldsThePurge() throws Exception {
        String job = insertJob(member);
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch answer = new CountDownLatch(1);
        doAnswer(call -> {
            sending.countDown();
            answer.await(30, TimeUnit.SECONDS);
            return new float[1536];
        }).when(embeddings).generate(anyString());
        VectorFacade vectors = context.getBean(VectorFacade.class);
        var call = CompletableFuture.runAsync(() -> vectors.generateAndSaveVector(job, "JOB", "synthetic"));
        assertThat(sending.await(10, TimeUnit.SECONDS)).isTrue();

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);
        await(() -> !"ACCEPTED".equals(state(member)) && !"CLEANING".equals(state(member)));
        assertThat(state(member)).isNotEqualTo("PURGED");
        answer.countDown();
        call.get(30, TimeUnit.SECONDS);
        await(() -> "PURGED".equals(state(member)));

        vectors.generateAndSaveVector(job, "JOB", "synthetic");
        verify(embeddings, times(1)).generate(anyString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM job_vectors WHERE job_id = ?", Long.class, job))
                .isZero();
    }

    @Test
    @DisplayName("Derived copies cannot be written for a job or resume that is gone")
    void derivedRowsNeedTheirSource() {
        String gone = UUID.randomUUID().toString();

        assertThatThrownBy(() -> jdbc.update("INSERT INTO job_vectors (id, job_id, status) VALUES (?, ?, 'FAILED')",
                UUID.randomUUID().toString(), gone)).hasMessageContaining("account_purge_restricted");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO job_dataset (external_id, source) "
                + "VALUES (?, 'USER_SUBMITTED')", gone)).hasMessageContaining("account_purge_restricted");
    }

    @Test
    @DisplayName("Copies of a conversation the user deleted earlier are removed too")
    void deletedConversationsCopiesAreRemoved() throws Exception {
        String conversation = seedContent(member);
        Path attachment = STORAGE.resolve("resumes/conversations/" + conversation + "/earlier.txt");
        Files.createDirectories(attachment.getParent());
        Files.writeString(attachment, "synthetic");
        jdbc.update("DELETE FROM conversations WHERE id = ?", conversation);
        rabbit.convertAndSend("", RabbitMqConfig.QUEUE_DLQ, Map.of("conversationId", conversation));

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);
        await(() -> "PURGED".equals(state(member)));

        assertThat(ownersIn(RabbitMqConfig.QUEUE_DLQ)).doesNotContain(conversation);
        assertThat(attachment).doesNotExist();
    }

    @Test
    @DisplayName("A queued command whose owners disagree, or cannot be read, is not guessed")
    void ambiguousCommandsHaveNoOwner() {
        String job = insertJob(member);

        assertThat(owner("{\"userId\":\"" + bystander.getId() + "\",\"jobId\":\"" + job + "\"}")).isNull();
        assertThat(owner("{\"userId\":\"" + member.getId() + "\",\"jobId\":\"" + job + "\"}"))
                .isEqualTo(member.getId().toString());
        assertThat(owner("{\"query\":\"a\\u0000b\"}")).isNull();
    }

    private String owner(String payload) {
        return jdbc.queryForObject("SELECT outbox_owner(?)", String.class, payload);
    }

    @Test
    @DisplayName("Simultaneous requests record one task and one audit entry")
    void concurrentSelfDeletionsAreAcceptedOnce() throws Exception {
        String memberToken = token(member, "JOB_SEEKER");
        String hold = grantWork(member);

        List<HttpStatusCode> statuses = race(
                () -> selfDelete(memberToken, member.getEmail(), null).getStatusCode(),
                () -> selfDelete(memberToken, member.getEmail(), null).getStatusCode());

        assertThat(statuses).contains(HttpStatus.ACCEPTED)
                .allMatch(status -> status == HttpStatus.ACCEPTED || status == HttpStatus.UNAUTHORIZED
                        || status == HttpStatus.BAD_REQUEST);
        assertThat(tasks(member)).isEqualTo(1);
        assertThat(auditCount(member, "PURGE_USER")).isEqualTo(1);
        releaseWork(hold);
    }

    @Test
    @DisplayName("A restore racing a purge leaves either a restored account or a task, never both")
    void restoreRacingPurge() throws Exception {
        String adminToken = token(admin, "ADMIN");
        for (int round = 0; round < 8; round++) {
            User target = account(UserRole.JOB_SEEKER);
            softDelete(target, adminToken);
            long seen = version(target);

            race(() -> purge(target, adminToken, PASSWORD, seen).getStatusCode(),
                    () -> adminPost(target, "restore", adminToken,
                            Map.of("password", PASSWORD, "expectedVersion", seen)).getStatusCode());

            boolean accepted = auditCount(target, "PURGE_USER") == 1;
            assertThat(auditCount(target, "RESTORE_USER") == 1).isNotEqualTo(accepted);
        }
    }

    @Test
    @DisplayName("An acceptance that cannot be recorded leaves the account untouched")
    void failedAcceptanceChangesNothing() {
        String memberToken = token(member, "JOB_SEEKER");
        doThrow(new IllegalStateException("synthetic audit failure")).when(audit).save(any());

        assertThat(selfDelete(memberToken, member.getEmail(), null).getStatusCode())
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);

        assertThat(tasks(member)).isZero();
        assertThat(get("/v1/profile", memberToken).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("A failed row removal keeps every row and succeeds on the next attempt")
    void rowRemovalIsAllOrNothing() {
        seedContent(member);
        CountDownLatch failed = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(call -> {
            if (member.getId().equals(call.getArgument(0)) && failed.getCount() > 0) {
                call.callRealMethod();
                failed.countDown();
                throw new IllegalStateException("synthetic failure after the deletes");
            }
            return call.callRealMethod();
        }).when(purger).purge(any());

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        await(() -> failed.getCount() == 0);
        await(() -> "PURGED".equals(state(member)));
        assertRemoved(member);
        assertThat(jdbc.queryForObject("SELECT attempts FROM account_purge WHERE user_id = ?", Integer.class,
                member.getId().toString())).isEqualTo(1);
    }

    @Test
    @DisplayName("Competing purge workers cannot hold the same task")
    void onlyOneWorkerClaimsATask() throws Exception {
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);
        String id = member.getId().toString();
        jdbc.update("UPDATE account_purge SET next_attempt_at = now() + interval '1 hour' WHERE state <> 'PURGED' "
                + "AND user_id <> ?", id);
        jdbc.update("UPDATE account_purge SET claim_id = NULL, claimed_until = NULL, "
                + "next_attempt_at = now() - interval '1 minute' WHERE user_id = ?", id);
        LocalDateTime now = LocalDateTime.now();

        List<Boolean> claimed = race(
                () -> purges.claimDue(UUID.randomUUID().toString(), now, now.plusMinutes(1)).isPresent(),
                () -> purges.claimDue(UUID.randomUUID().toString(), now, now.plusMinutes(1)).isPresent());

        assertThat(claimed).filteredOn(Boolean::booleanValue).hasSizeLessThanOrEqualTo(1);
        jdbc.update("UPDATE account_purge SET claim_id = NULL, claimed_until = NULL WHERE user_id = ?", id);
        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
    }

    @Test
    @DisplayName("An upload that finishes after acceptance leaves neither a row nor an object")
    void lateUploadIsDiscarded() throws Exception {
        String memberToken = token(member, "JOB_SEEKER");
        String conversation = seedContent(member);
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(call -> {
            writing.countDown();
            resume.await(60, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(storage).upload(contains(conversation), any(), anyLong(), anyString());
        CompletableFuture<Void> upload = CompletableFuture.runAsync(() -> uploadResponse(memberToken, conversation));
        assertThat(writing.await(30, TimeUnit.SECONDS)).isTrue();

        selfDelete(memberToken, member.getEmail(), null);
        Thread.sleep(1_000);
        assertThat(state(member)).isNotEqualTo("PURGED");

        resume.countDown();
        upload.get(30, TimeUnit.SECONDS);
        await(() -> "PURGED".equals(state(member)));
        assertThat(filesContaining(conversation)).isEmpty();
    }

    @Test
    @DisplayName("A reservation left by a crashed writer waits for an operator, then its object is removed")
    void abandonedReservationNeedsVerification() throws IOException {
        String id = member.getId().toString();
        String key = "conversations/" + conversationId(id) + "/abandoned_note.txt";
        jdbc.update("INSERT INTO stored_file (object_key, user_id, state, updated_at) "
                + "VALUES (?, ?, 'RESERVED', now() - interval '1 day')", key, id);
        Files.createDirectories(STORAGE.resolve("resumes").resolve(key).getParent());
        Files.writeString(STORAGE.resolve("resumes").resolve(key), "synthetic");
        String adminToken = token(admin, "ADMIN");

        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        await(() -> "NEEDS_VERIFICATION".equals(state(member)));
        assertThat(STORAGE.resolve("resumes").resolve(key)).exists();
        assertThat(exchange(HttpMethod.POST, "/api/admin/v1/purges/" + id + "/verify", adminToken,
                Map.of("password", PASSWORD, "evidence", "the writing process exited"), null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        await(() -> "PURGED".equals(state(member)));
        assertThat(STORAGE.resolve("resumes").resolve(key)).doesNotExist();
    }

    @Test
    @DisplayName("Every command type is attributed to its owner, and an unknown one is never sent")
    void commandsAreAttributed() {
        seedContent(member);
        String id = member.getId().toString();
        String versionId = jdbc.queryForObject("SELECT v.id::text FROM resume_versions v JOIN resume_groups g "
                + "ON g.id = v.group_id WHERE g.user_id = ?", String.class, member.getId());
        String jobId = jdbc.queryForObject("SELECT id FROM jobs WHERE user_id = ?", String.class, id);
        List<Object> commands = List.of(
                new ResumeParseCommand(versionId, "resumes/x.pdf", "pdf"),
                new JobParseCommand(jobId, "https://example.com", false),
                new ConversationRequestCommand(conversationId(id), id, List.of(), "hi", List.of(), null, null, null,
                        List.of(), false, "en", UUID.randomUUID().toString()),
                new ConversationCompactCommand(conversationId(id), id, List.of(), 0),
                new JobRankCommand("m", id, versionId, "text", "q", List.of(), Map.of()),
                new UserFeedbackCommand("m", member.getId(), versionId, jobId, "APPLY", 1.0, null, null));

        for (Object command : commands) {
            assertThat(jdbc.queryForObject("SELECT outbox_owner(?)", String.class, json(command)))
                    .as(command.getClass().getSimpleName()).isEqualTo(id);
        }
        String orphan = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO outbox_message (id, exchange, routing_key, payload, status, attempt_count, "
                + "next_attempt_at) VALUES (?, 'ai.direct.exchange', 'ai.req.job.parse', ?, 'PENDING', 0, "
                + "now() - interval '1 day')", orphan, "{\"jobId\":\"" + UUID.randomUUID() + "\"}");
        await(() -> "DEAD".equals(jdbc.queryForObject("SELECT status FROM outbox_message WHERE id = ?",
                String.class, orphan)));
        assertThat(jdbc.queryForObject("SELECT payload FROM outbox_message WHERE id = ?", String.class, orphan))
                .isEqualTo("{}");
    }

    @Test
    @DisplayName("A late AI result is acknowledged without writing or dead-lettering it")
    void lateResultIsDiscarded() throws Exception {
        String id = member.getId().toString();
        String conversation = seedContent(member);
        String requestId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO messages (id, conversation_id, role, content, sequence) "
                + "VALUES (?, ?, 'USER', 'hi', 1)", UUID.randomUUID().toString(), conversation);
        jdbc.update("UPDATE conversations SET ai_reply_status = 'PENDING', ai_reply_request_id = ?, "
                + "ai_reply_started_at = now(), ai_reply_user_message_sequence = 1 WHERE id = ?",
                requestId, conversation);
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        rabbit.send("", "backend.queue.conversation", MessageBuilder.withBody(json(new AiResultEvent(conversation,
                        "CONVERSATION_REPLY", "FAILED", Map.of("requestId", requestId), "UNKNOWN", null, 1,
                        UUID.randomUUID().toString(), requestId)).getBytes(StandardCharsets.UTF_8))
                .setContentType(MediaType.APPLICATION_JSON_VALUE).build());
        Thread.sleep(3_000);

        assertThat(ownersIn("backend.queue.conversation")).doesNotContain(conversation);
        assertThat(ownersIn(DEAD_LETTER_QUEUE)).doesNotContain(conversation);
        assertThat(jdbc.queryForObject("SELECT ai_reply_status FROM conversations WHERE id = ?", String.class,
                conversation)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE conversation_id = ?", Long.class,
                conversation)).isEqualTo(1);
        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
    }

    @Test
    @DisplayName("Uploads and new versions get their vectors, and nothing external runs inside a business transaction")
    void vectorsAreBuiltOutsideTheBusinessTransaction() throws Exception {
        List<String> insideTransaction = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                insideTransaction.add("embedding");
            }
            return new float[1536];
        }).when(embeddings).generate(anyString());
        doAnswer(call -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                insideTransaction.add("storage");
            }
            return call.callRealMethod();
        }).when(storage).upload(anyString(), any(), anyLong(), anyString());
        String memberToken = token(member, "JOB_SEEKER");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(memberToken);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.TEXT_PLAIN);
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new HttpEntity<>(new ByteArrayResource("synthetic".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "cv.txt";
            }
        }, partHeaders));

        ResponseEntity<String> uploaded = rest.exchange("/v1/resumes", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
        assertThat(uploaded.getStatusCode().is2xxSuccessful()).as(uploaded.getBody()).isTrue();
        String group = mapper.readTree(uploaded.getBody()).path("data").path("groupId").asText();
        await(() -> vectorsOf(group) == 1);

        ResponseEntity<String> version = exchange(HttpMethod.POST, "/v1/resumes/groups/" + group + "/versions",
                memberToken, Map.of(), null);
        assertThat(version.getStatusCode().is2xxSuccessful()).as(version.getBody()).isTrue();
        await(() -> vectorsOf(group) == 2);

        upload(memberToken, seedContent(member), "note.txt");
        assertThat(insideTransaction).isEmpty();
    }

    private long vectorsOf(String group) {
        return jdbc.queryForObject("SELECT count(*) FROM resume_vectors r JOIN resume_versions v "
                + "ON v.id::text = r.resume_version_id::text WHERE v.group_id::text = ? AND r.status = 'COMPLETED'",
                Long.class, group);
    }

    @Test
    @DisplayName("A late parse result is acknowledged without writing or dead-lettering it")
    void lateParseResultsAreDiscarded() throws Exception {
        seedContent(member);
        String job = insertJob(member);
        jdbc.update("UPDATE jobs SET status = 'PARSING' WHERE id = ?", job);
        String version = jdbc.queryForObject("SELECT v.id::text FROM resume_versions v JOIN resume_groups g "
                + "ON g.id::text = v.group_id::text WHERE g.user_id::text = ?", String.class,
                member.getId().toString());
        String hold = grantWork(member);
        selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null);

        deliver(RabbitMqConfig.QUEUE_RES_RESUME_PARSE, new AiResultEvent(version, "RESUME_PARSE", "COMPLETED",
                Map.of("parsedContent", Map.of("name", "synthetic")), null, null));
        deliver(RabbitMqConfig.QUEUE_RES_JOB_PARSE, new AiResultEvent(job, "JOB_PARSE", "COMPLETED",
                Map.of("title", "t", "company", "c", "description", "d", "requirements", List.of()), null, null));
        Thread.sleep(4_000);

        for (String queue : List.of(RabbitMqConfig.QUEUE_RES_RESUME_PARSE, RabbitMqConfig.QUEUE_RES_JOB_PARSE,
                DEAD_LETTER_QUEUE)) {
            assertThat(ownersIn(queue)).as(queue).doesNotContain(version, job);
        }
        releaseWork(hold);
        await(() -> "PURGED".equals(state(member)));
    }

    private void deliver(String queue, AiResultEvent event) {
        rabbit.send("", queue, MessageBuilder.withBody(json(event).getBytes(StandardCharsets.UTF_8))
                .setContentType(MediaType.APPLICATION_JSON_VALUE).build());
    }

    @Test
    @DisplayName("One account's progress secret says nothing about another's")
    void progressSecretsAreBoundToTheirTask() {
        String hold = grantWork(member);
        String mine = progressCookie(selfDelete(token(member, "JOB_SEEKER"), member.getEmail(), null));
        String theirs = progressCookie(selfDelete(token(bystander, "JOB_SEEKER"), bystander.getEmail(), null));

        await(() -> "PURGED".equals(progressState(theirs)));

        assertThat(mine).isNotEqualTo(theirs);
        assertThat(progressState(mine)).isNotEqualTo("PURGED");
        releaseWork(hold);
        await(() -> "PURGED".equals(progressState(mine)));
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> List<T> race(Supplier<T> first, Supplier<T> second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<T>> runners = Stream.of(first, second).map(action -> CompletableFuture.supplyAsync(() -> {
            try {
                start.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return action.get();
        })).toList();
        start.countDown();
        List<T> results = new ArrayList<>();
        for (CompletableFuture<T> runner : runners) {
            results.add(runner.get(60, TimeUnit.SECONDS));
        }
        return results;
    }

    private String seedContent(User user) {
        String id = user.getId().toString();
        String conversation = conversationId(id);
        jdbc.update("INSERT INTO conversations (id, user_id, title, status, ai_reply_status, created_at, updated_at) "
                + "VALUES (?, ?, 't', 'ACTIVE', 'IDLE', now(), now())", conversation, id);
        UUID group = UUID.randomUUID();
        jdbc.update("INSERT INTO resume_groups (id, user_id, title) VALUES (?, ?, 'cv')", group, user.getId());
        jdbc.update("INSERT INTO resume_versions (id, group_id, version_type, status, parse_status) "
                + "VALUES (?, ?, 'ORIGINAL', 'ACTIVE', 'PENDING')", UUID.randomUUID(), group);
        insertJob(user);
        return conversation;
    }

    private String insertJob(User user) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO jobs (id, user_id, original_url, status, created_at, updated_at) "
                        + "VALUES (?, ?, 'https://example.com', 'PENDING', now(), now())",
                id, user.getId().toString());
        jdbc.update("INSERT INTO job_dataset (external_id, source) VALUES (?, 'USER_SUBMITTED')", id);
        return id;
    }

    private static String payload(User user) {
        return "{\"userId\":\"" + user.getId() + "\",\"requestId\":\"" + UUID.randomUUID() + "\"}";
    }

    private void insertOutbox(User user) {
        jdbc.update("INSERT INTO outbox_message (id, exchange, routing_key, payload, status, attempt_count, "
                        + "next_attempt_at) VALUES (?, 'ai.direct.exchange', 'ai.req.conversation', ?, 'PENDING', 0, "
                        + "now() - interval '1 day')", UUID.randomUUID().toString(), payload(user));
    }

    /** Reads every ready message of a queue and puts them back. */
    private String ownersIn(String queue) {
        return rabbit.execute(channel -> {
            StringBuilder bodies = new StringBuilder();
            List<Long> tags = new ArrayList<>();
            for (var got = channel.basicGet(queue, false); got != null; got = channel.basicGet(queue, false)) {
                bodies.append(new String(got.getBody(), StandardCharsets.UTF_8));
                tags.add(got.getEnvelope().getDeliveryTag());
            }
            for (long tag : tags) {
                channel.basicNack(tag, false, true);
            }
            return bodies.toString();
        });
    }

    private List<Path> filesContaining(String part) throws IOException {
        try (var paths = Files.walk(STORAGE)) {
            return paths.filter(Files::isRegularFile).filter(path -> path.toString().contains(part)).toList();
        }
    }

    private static String conversationId(String userId) {
        return UUID.nameUUIDFromBytes(userId.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void upload(String token, String conversation, String name) {
        ResponseEntity<String> response = uploadResponse(token, conversation, name);
        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
    }

    private ResponseEntity<String> uploadResponse(String token, String conversation) {
        return uploadResponse(token, conversation, "late.txt");
    }

    private ResponseEntity<String> uploadResponse(String token, String conversation, String name) {
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.TEXT_PLAIN);
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("file", new HttpEntity<>(new ByteArrayResource("synthetic".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return name;
            }
        }, partHeaders));
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        return rest.postForEntity("/v1/conversations/" + conversation + "/files",
                new HttpEntity<>(body, headers), String.class);
    }

    private ResponseEntity<String> work(HttpMethod method, String path, String key, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Internal-API-Key", key);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private boolean granted(Map<String, String> refs) {
        ResponseEntity<String> response = work(HttpMethod.POST, "/internal/ai/work", INTERNAL_KEY, refs);
        boolean granted = JsonPath.read(response.getBody(), "$.data.granted");
        if (granted) {
            releaseWork(JsonPath.read(response.getBody(), "$.data.workId"));
        }
        return granted;
    }

    private String grantWork(User user) {
        return JsonPath.read(work(HttpMethod.POST, "/internal/ai/work", INTERNAL_KEY,
                Map.of("userId", user.getId().toString())).getBody(), "$.data.workId");
    }

    private void releaseWork(String workId) {
        assertThat(work(HttpMethod.DELETE, "/internal/ai/work/" + workId, INTERNAL_KEY, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<String> selfDelete(String token, String email, String cookie) {
        return exchange(HttpMethod.DELETE, "/v1/profile/account", token, Map.of("email", email), cookie);
    }

    private static String progressCookie(ResponseEntity<String> response) {
        return response.getHeaders().get(HttpHeaders.SET_COOKIE).stream()
                .filter(value -> value.startsWith("purgeProgress=")).findFirst().orElseThrow().split(";")[0];
    }

    private ResponseEntity<String> progress(String cookie) {
        HttpHeaders headers = new HttpHeaders();
        if (cookie != null) {
            headers.set(HttpHeaders.COOKIE, cookie);
        }
        return rest.exchange("/v1/profile/account/progress", HttpMethod.GET, new HttpEntity<>(headers),
                String.class);
    }

    private String progressState(String cookie) {
        return JsonPath.read(progress(cookie).getBody(), "$.data.state");
    }

    private ResponseEntity<String> exchange(HttpMethod method, String path, String token, Object body,
                                            String cookie) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        if (cookie != null) {
            headers.set(HttpHeaders.COOKIE, cookie);
        }
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private ResponseEntity<String> get(String path, String token) {
        return exchange(HttpMethod.GET, path, token, null, null);
    }

    private void softDelete(User target, String adminToken) {
        assertThat(exchange(HttpMethod.DELETE, "/api/admin/v1/users/" + target.getId(), adminToken,
                Map.of("password", PASSWORD), null).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<String> adminPost(User target, String action, String adminToken, Object body) {
        return exchange(HttpMethod.POST, "/api/admin/v1/users/" + target.getId() + "/" + action, adminToken, body,
                null);
    }

    private ResponseEntity<String> purge(User target, String adminToken, String password, long expectedVersion) {
        return adminPost(target, "purge", adminToken, Map.of("password", password, "expectedVersion",
                expectedVersion, "intent", "PERMANENT_PURGE"));
    }

    private User account(UserRole role) {
        User user = User.create(UUID.randomUUID() + "@example.com", OAuthProvider.EMAIL);
        user.updateRole(role);
        User saved = users.save(user);
        credentials.save(UserCredential.createPassword(saved.getId(), encoder.encode(PASSWORD)));
        profiles.save(UserProfile.create(saved.getId()));
        return saved;
    }

    private String token(User user, String role) {
        return tokens.generateTokenPair(user.getId().toString(), role).getAccessToken();
    }

    private long version(User user) {
        return jdbc.queryForObject("SELECT version FROM users WHERE id = ?", Long.class, user.getId());
    }

    private String state(User user) {
        return jdbc.queryForList("SELECT state FROM account_purge WHERE user_id = ?", String.class,
                user.getId().toString()).stream().findFirst().orElse("NONE");
    }

    private long tasks(User user) {
        return jdbc.queryForObject("SELECT count(*) FROM account_purge WHERE user_id = ?", Long.class,
                user.getId().toString());
    }

    private long auditCount(User target, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM admin_audit_log WHERE target_id = ? AND action = ?",
                Long.class, target.getId().toString(), action);
    }

    private long datasetRows() {
        return jdbc.queryForObject("SELECT count(*) FROM job_dataset d WHERE d.source = 'USER_SUBMITTED' "
                + "AND NOT EXISTS (SELECT 1 FROM jobs j WHERE j.id::text = d.external_id)", Long.class);
    }

    private void assertRemoved(User user) {
        assertThat(datasetRows()).isZero();
        assertThat(rows(user)).containsOnly(0L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_message WHERE owner_user_id = ?", Long.class,
                user.getId().toString())).isZero();
    }

    private void assertKept(User user) {
        assertThat(rows(user)).containsExactly(1L, 1L, 1L, 1L);
    }

    private List<Long> rows(User user) {
        String id = user.getId().toString();
        return List.of(
                jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, user.getId()),
                jdbc.queryForObject("SELECT count(*) FROM jobs WHERE user_id = ?", Long.class, id),
                jdbc.queryForObject("SELECT count(*) FROM conversations WHERE user_id = ?", Long.class, id),
                jdbc.queryForObject("SELECT count(*) FROM resume_groups WHERE user_id = ?", Long.class,
                        user.getId()));
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(40).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition reached in time").isLessThan(deadline);
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }
}
