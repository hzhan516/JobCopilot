package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.dto.response.PurgeProgressResponse;
import io.jobcopilot.resumeassistant.api.user.facade.AccountFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.AuditLog;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountDeletionException;
import io.jobcopilot.resumeassistant.domain.user.exception.PurgeUnavailableException;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountDeletionService implements AccountFacade {

    private static final Duration PROGRESS_LIFETIME = Duration.ofHours(24);

    private final UserRepository userRepository;
    private final AccountPurgeRepository purges;
    private final AuditLogRepository auditLogs;
    private final AccountPurgeSettings settings;

    @Override
    @Transactional(timeout = 30)
    public void deleteOwnAccount(UUID userId, String emailConfirmation, String progressToken) {
        // Locks before the first read, so a concurrent role or status change cannot slip in between.
        userRepository.lockForAdminChange(List.of(userId));
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AccountDeletionException("account.delete.not.found"));
        // Administrators are removed by another administrator, which also keeps one always available.
        if (user.getRole() == UserRole.ADMIN) {
            throw new AccountDeletionException("account.delete.admin.forbidden");
        }
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AccountDeletionException("account.delete.not.found");
        }
        if (!matches(user.getEmail(), emailConfirmation)) {
            throw new AccountDeletionException("account.delete.email.mismatch");
        }
        if (!settings.enabled()) {
            throw new PurgeUnavailableException();
        }
        if (!purges.accept(userId, PurgeOrigin.SELF)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        purges.attachProgressToken(userId, hash(progressToken), now.plus(PROGRESS_LIFETIME));
        auditLogs.save(AuditLog.builder()
                .id(UUID.randomUUID())
                .action("PURGE_USER").targetType("user").targetId(userId.toString())
                .details("origin=SELF").createdAt(now)
                .build());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PurgeProgressResponse> progress(String progressToken) {
        return purges.findByProgressToken(hash(progressToken), LocalDateTime.now())
                .map(task -> new PurgeProgressResponse(task.state().name(), task.requestedAt(), task.completedAt()));
    }

    @Override
    public boolean purgeAvailable() {
        return settings.enabled();
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }

    private static boolean matches(String email, String typed) {
        return typed != null && email.strip().toLowerCase(Locale.ROOT).equals(typed.strip().toLowerCase(Locale.ROOT));
    }
}
