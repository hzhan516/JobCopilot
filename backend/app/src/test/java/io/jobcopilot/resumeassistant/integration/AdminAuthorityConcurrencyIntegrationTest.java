package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminUserFacade;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.entity.UserCredential;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

@DisplayName("Concurrent administrator changes on two database connections")
class AdminAuthorityConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Synthetic-pass-1";
    private static final long TIMEOUT_SECONDS = 20;

    @Autowired private AdminUserFacade facade;
    @Autowired private UserRepository users;
    @Autowired private UserCredentialRepository credentials;
    @Autowired private PasswordEncoder encoder;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;

    @MockitoSpyBean private AuditLogRepository auditLog;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private User first;
    private User second;
    private User member;

    @BeforeEach
    void leaveExactlyTwoActiveAdmins() {
        jdbc.update("UPDATE users SET role = 'JOB_SEEKER' WHERE role = 'ADMIN'");
        first = account(UserRole.ADMIN);
        second = account(UserRole.ADMIN);
        member = account(UserRole.JOB_SEEKER);
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("A demotion that commits first stops the demoted administrator's pending write")
    void committedDemotionBlocksTheWrite() throws Exception {
        Future<?> write = whileHolding(
                () -> facade.updateUserRole(second.getId(), "JOB_SEEKER", first.getId(), null),
                () -> facade.deleteUser(member.getId(), second.getId(), PASSWORD, null));

        assertRefused(write, AdminOperationException.Reason.FORBIDDEN);
        assertThat(column(member, "status")).isEqualTo("ACTIVE");
        assertThat(auditCount(member)).isZero();
    }

    @Test
    @DisplayName("Two administrators suspending each other leave one active administrator")
    void mutualSuspensionKeepsOneAdmin() throws Exception {
        Future<?> write = whileHolding(
                () -> facade.updateUserStatus(second.getId(), "SUSPENDED", first.getId(), null),
                () -> facade.updateUserStatus(first.getId(), "SUSPENDED", second.getId(), null));

        assertRefused(write, AdminOperationException.Reason.FORBIDDEN);
        assertThat(column(first, "status")).isEqualTo("ACTIVE");
        assertThat(column(second, "status")).isEqualTo("SUSPENDED");
        assertThat(auditCount(first)).isZero();
        assertThat(auditCount(second)).isEqualTo(1);
    }

    @Test
    @DisplayName("A failed audit write rolls the status change back")
    void failedAuditRollsTheChangeBack() {
        doThrow(new IllegalStateException("audit down")).when(auditLog).save(any());

        assertThatThrownBy(() -> facade.deleteUser(member.getId(), first.getId(), PASSWORD, null))
                .hasMessageContaining("audit down");

        assertThat(column(member, "status")).isEqualTo("ACTIVE");
        assertThat(column(member, "version")).isEqualTo("0");
    }

    /** Runs the leading change, keeps it uncommitted until the trailing one blocks on it, then commits. */
    private Future<?> whileHolding(Runnable leading, Runnable trailing) throws Exception {
        CountDownLatch applied = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> holder = threads.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            leading.run();
            applied.countDown();
            awaitQuietly(commit);
        }));
        assertThat(applied.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

        Future<?> follower = threads.submit(trailing);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!follower.isDone() && !someoneWaitsForALock() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        commit.countDown();
        holder.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return follower;
    }

    private boolean someoneWaitsForALock() {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'",
                Long.class) > 0;
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void assertRefused(Future<?> write, AdminOperationException.Reason reason) {
        assertThatThrownBy(() -> write.get(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(AdminOperationException.class)
                .extracting("reason").isEqualTo(reason);
    }

    private User account(UserRole role) {
        User user = User.create(UUID.randomUUID() + "@example.com", OAuthProvider.EMAIL);
        user.updateRole(role);
        User saved = users.save(user);
        credentials.save(UserCredential.createPassword(saved.getId(), encoder.encode(PASSWORD)));
        return saved;
    }

    private String column(User user, String name) {
        return jdbc.queryForObject("SELECT " + name + "::text FROM users WHERE id = ?", String.class, user.getId());
    }

    private long auditCount(User target) {
        return jdbc.queryForObject("SELECT count(*) FROM admin_audit_log WHERE target_id = ?",
                Long.class, target.getId().toString());
    }
}
