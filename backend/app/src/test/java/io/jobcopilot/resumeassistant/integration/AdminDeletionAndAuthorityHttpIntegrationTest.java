package io.jobcopilot.resumeassistant.integration;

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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Soft deletion, paused purge and current authority over HTTP")
class AdminDeletionAndAuthorityHttpIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Synthetic-pass-1";

    @Autowired private TestRestTemplate rest;
    @Autowired private TokenService tokens;
    @Autowired private UserRepository users;
    @Autowired private UserCredentialRepository credentials;
    @Autowired private UserProfileRepository profiles;
    @Autowired private PasswordEncoder encoder;
    @Autowired private JdbcTemplate jdbc;

    private User admin;
    private User member;
    private String adminToken;

    @BeforeEach
    void createAccounts() {
        // Hibernate cannot create the vector tables here; a purge needs them to exist to be observable.
        jdbc.execute("CREATE TABLE IF NOT EXISTS resume_vectors (id VARCHAR(64) PRIMARY KEY, "
                + "resume_version_id VARCHAR(64) NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS job_vectors (id VARCHAR(64) PRIMARY KEY, "
                + "job_id VARCHAR(64) NOT NULL)");
        admin = account(UserRole.ADMIN);
        member = account(UserRole.JOB_SEEKER);
        adminToken = token(admin, "ADMIN");
    }

    @Test
    @DisplayName("Repeating a delete keeps the account and writes one audit entry")
    void repeatedDeleteKeepsTheAccount() {
        assertThat(delete(member, Map.of("password", PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(delete(member, Map.of("password", PASSWORD)).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertKept(member, "DELETED");
        assertThat(auditCount(member, "DELETE_USER")).isEqualTo(1);
        assertThat(auditCount(member, "PURGE_USER")).isZero();
    }

    @Test
    @DisplayName("The generic status and role endpoints can neither delete nor revive an account")
    void genericEndpointsCannotBypassDeletion() {
        assertThat(put(member, "status", Map.of("status", "DELETED")).getStatusCode().is4xxClientError()).isTrue();
        assertKept(member, "ACTIVE");

        delete(member, Map.of("password", PASSWORD));

        assertThat(put(member, "status", Map.of("status", "ACTIVE")).getStatusCode().is4xxClientError()).isTrue();
        assertThat(put(member, "role", Map.of("role", "ADMIN")).getStatusCode().is4xxClientError()).isTrue();
        assertKept(member, "DELETED");
    }

    @Test
    @DisplayName("After a restore, an earlier delete confirmation is refused")
    void staleDeleteAfterRestoreIsRefused() {
        long seen = version(member);
        delete(member, Map.of("password", PASSWORD, "expectedVersion", seen));
        assertThat(post(member, "restore", Map.of("password", PASSWORD, "expectedVersion", version(member)))
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> replay = delete(member, Map.of("password", PASSWORD, "expectedVersion", seen));

        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertKept(member, "SUSPENDED");
    }

    @Test
    @DisplayName("A purge request is authorized first and then refused without removing anything")
    void purgeIsPaused() {
        delete(member, Map.of("password", PASSWORD));
        Map<String, Object> confirmed = Map.of("password", PASSWORD, "expectedVersion", version(member),
                "intent", "PERMANENT_PURGE");

        ResponseEntity<String> response = post(member, "purge", confirmed);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).contains("PURGE_UNAVAILABLE");
        assertThat(post(member, "purge", Map.of("password", "wrong-password", "expectedVersion", version(member),
                "intent", "PERMANENT_PURGE")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post(member, "purge", Map.of("password", PASSWORD, "expectedVersion", version(member)))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertKept(member, "DELETED");
    }

    @Test
    @DisplayName("Self-service deletion is refused and the account stays usable")
    void selfDeletionIsPaused() {
        String memberToken = token(member, "JOB_SEEKER");

        ResponseEntity<String> response = exchange(HttpMethod.DELETE, "/v1/profile/account", memberToken,
                Map.of("email", member.getEmail()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).contains("PURGE_UNAVAILABLE");
        assertKept(member, "ACTIVE");
        assertThat(exchange(HttpMethod.GET, "/v1/profile", memberToken, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("A token issued before a demotion or promotion no longer authorizes")
    void roleChangeInvalidatesEarlierTokens() {
        String memberToken = token(member, "JOB_SEEKER");
        assertThat(listUsers(adminToken).getStatusCode()).isEqualTo(HttpStatus.OK);

        jdbc.update("UPDATE users SET role = 'JOB_SEEKER' WHERE id = ?", admin.getId());
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", member.getId());

        assertThat(listUsers(adminToken).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(listUsers(memberToken).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(listUsers(token(member, "ADMIN")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listUsers(token(admin, "JOB_SEEKER")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("A refresh token follows a demotion but never gains administrator rights")
    void refreshNeverElevates() {
        String memberRefresh = tokens.generateTokenPair(member.getId().toString(), "JOB_SEEKER").getRefreshToken();
        String adminRefresh = tokens.generateTokenPair(admin.getId().toString(), "ADMIN").getRefreshToken();
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", member.getId());
        jdbc.update("UPDATE users SET role = 'JOB_SEEKER' WHERE id = ?", admin.getId());

        assertThat(refresh(memberRefresh).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<String> demoted = refresh(adminRefresh);
        assertThat(demoted.getStatusCode()).isEqualTo(HttpStatus.OK);
        String accessToken = com.jayway.jsonpath.JsonPath.read(demoted.getBody(), "$.data.accessToken");
        assertThat(tokens.getRoleFromToken(accessToken)).isEqualTo("JOB_SEEKER");
    }

    @Test
    @DisplayName("Replaying a versioned delete succeeds until the account has been restored and deleted again")
    void versionedReplayIsStableUntilSuperseded() {
        Map<String, Object> first = Map.of("password", PASSWORD, "expectedVersion", version(member));
        assertThat(delete(member, first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(delete(member, first).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(auditCount(member, "DELETE_USER")).isEqualTo(1);

        post(member, "restore", Map.of("password", PASSWORD, "expectedVersion", version(member)));
        delete(member, Map.of("password", PASSWORD, "expectedVersion", version(member)));

        assertThat(delete(member, first).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(auditCount(member, "DELETE_USER")).isEqualTo(2);
    }

    private ResponseEntity<String> refresh(String refreshToken) {
        return rest.postForEntity("/v1/auth/refresh", Map.of("refreshToken", refreshToken), String.class);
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

    private ResponseEntity<String> exchange(HttpMethod method, String path, String token, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private ResponseEntity<String> listUsers(String token) {
        return exchange(HttpMethod.GET, "/api/admin/v1/users?page=0&size=20", token, null);
    }

    private ResponseEntity<String> delete(User target, Map<String, Object> body) {
        return exchange(HttpMethod.DELETE, "/api/admin/v1/users/" + target.getId(), adminToken, body);
    }

    private ResponseEntity<String> put(User target, String action, Map<String, Object> body) {
        return exchange(HttpMethod.PUT, "/api/admin/v1/users/" + target.getId() + "/" + action, adminToken, body);
    }

    private ResponseEntity<String> post(User target, String action, Map<String, Object> body) {
        return exchange(HttpMethod.POST, "/api/admin/v1/users/" + target.getId() + "/" + action, adminToken, body);
    }

    private long version(User user) {
        return jdbc.queryForObject("SELECT version FROM users WHERE id = ?", Long.class, user.getId());
    }

    private long auditCount(User target, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM admin_audit_log WHERE target_id = ? AND action = ?",
                Long.class, target.getId().toString(), action);
    }

    private void assertKept(User user, String status) {
        assertThat(jdbc.queryForList("SELECT status FROM users WHERE id = ?", String.class, user.getId()))
                .containsExactly(status);
        assertThat(credentials.findByUserIdAndType(user.getId(),
                io.jobcopilot.resumeassistant.types.enums.CredentialType.PASSWORD)).isPresent();
        assertThat(profiles.findByUserId(user.getId())).isPresent();
    }
}
