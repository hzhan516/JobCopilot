package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.PurgeStatusResponse;
import io.jobcopilot.resumeassistant.application.user.AccountPurgeSettings;
import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.AccountPurge;
import io.jobcopilot.resumeassistant.domain.user.entity.AccountWorkSummary;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserListRequest;
import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserResponse;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminUserFacade;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminUserNotFoundException;
import io.jobcopilot.resumeassistant.domain.admin.entity.AuditLog;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.exception.PurgeUnavailableException;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;
import io.jobcopilot.resumeassistant.types.enums.CredentialType;
import io.jobcopilot.resumeassistant.types.common.PageResult;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@Transactional
public class AdminUserFacadeImpl implements AdminUserFacade {

    private static final int LISTED_PURGES = 100;
    private static final int MAX_EVIDENCE_LENGTH = 500;

    private static final String PURGE_INTENT = "PERMANENT_PURGE";

    private final AccountPurgeRepository purges;
    private final AccountWorkRepository works;
    private final StoredFileRepository files;
    private final AccountPurgeSettings purgeSettings;
    private final UserRepository userRepository;
    private final UserCredentialRepository userCredentialRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogRepository auditLogRepository;
    private final ResumeGroupRepository resumeGroupRepository;
    private final JobRepository jobRepository;
    private final ConversationRepository conversationRepository;

    @Override
    @Transactional(readOnly = true)
    public PageResult<AdminUserResponse> listUsers(AdminUserListRequest req) {
        var result = userRepository.findAll(req.page(), req.size());
        return PageResult.of(
                result.content().stream().map(this::toListResponse).toList(),
                req.page(), req.size(), result.totalElements());
    }

    @Override
    @Transactional(readOnly = true)
    public AdminUserResponse getUserDetail(UUID id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new AdminUserNotFoundException());
        return toDetailResponse(user);
    }

    @Override
    public AdminUserResponse updateUserRole(UUID id, String role, UUID adminUserId, Long expectedVersion) {
        User user = lockAndLoadTarget(id, adminUserId);
        rejectDeleted(user);
        requireVersion(user, expectedVersion);
        UserRole newRole = UserRole.valueOf(role);
        // The admin portal signs in with email and password only, so an account without a password cannot be one.
        if (newRole == UserRole.ADMIN && user.getAuthProvider() != OAuthProvider.EMAIL) {
            throw new AdminOperationException("admin.user.admin.requires.password");
        }
        if (newRole != UserRole.ADMIN) {
            requireAnotherActiveAdmin(user);
        }
        user.updateRole(newRole);
        var saved = userRepository.save(user);
        audit(adminUserId, "UPDATE_ROLE", "user", id.toString(), "role=" + role);
        return toListResponse(saved);
    }

    @Override
    public AdminUserResponse updateUserStatus(UUID id, String status, UUID adminUserId, Long expectedVersion) {
        User user = lockAndLoadTarget(id, adminUserId);
        rejectDeleted(user);
        UserStatus newStatus = UserStatus.valueOf(status);
        if (newStatus == UserStatus.DELETED) {
            throw new AdminOperationException("admin.user.deleted");
        }
        requireVersion(user, expectedVersion);
        if (newStatus != UserStatus.ACTIVE) {
            requireAnotherActiveAdmin(user);
        }
        user.updateStatus(newStatus);
        var saved = userRepository.save(user);
        audit(adminUserId, "UPDATE_STATUS", "user", id.toString(), "status=" + status);
        return toListResponse(saved);
    }

    @Override
    public void deleteUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion) {
        User user = lockAndLoadTarget(id, adminUserId);
        requireAdminPassword(adminUserId, adminPassword);
        if (user.getStatus() == UserStatus.DELETED) {
            requireReplayOfCurrentDeletion(user, expectedVersion);
            return;
        }
        requireVersion(user, expectedVersion);
        requireAnotherActiveAdmin(user);
        user.updateStatus(UserStatus.DELETED);
        userRepository.save(user);
        audit(adminUserId, "DELETE_USER", "user", id.toString(), null);
    }

    @Override
    public AdminUserResponse restoreUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion) {
        User user = lockAndLoadTarget(id, adminUserId);
        requireAdminPassword(adminUserId, adminPassword);
        requireConfirmedDeletedTarget(user, expectedVersion);
        if (purges.find(id).isPresent()) {
            throw new AdminOperationException(AdminOperationException.Reason.CONFLICT, "admin.user.purging");
        }
        user.updateStatus(UserStatus.SUSPENDED);
        var saved = userRepository.save(user);
        audit(adminUserId, "RESTORE_USER", "user", id.toString(), null);
        return toListResponse(saved);
    }

    @Override
    public void purgeUser(UUID id, UUID adminUserId, String adminPassword, Long expectedVersion, String intent) {
        User user = lockAndLoadTarget(id, adminUserId);
        requireAdminPassword(adminUserId, adminPassword);
        if (!PURGE_INTENT.equals(intent)) {
            throw new AdminOperationException("admin.user.confirmation.incomplete");
        }
        requireConfirmedDeletedTarget(user, expectedVersion);
        if (!purgeSettings.enabled()) {
            throw new PurgeUnavailableException();
        }
        if (purges.accept(id, PurgeOrigin.ADMIN)) {
            audit(adminUserId, "PURGE_USER", "user", id.toString(), "origin=ADMIN");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<PurgeStatusResponse> listPurges(UUID adminUserId) {
        requireActingAdmin(adminUserId);
        return purges.list(LISTED_PURGES).stream().map(this::toPurgeStatus).toList();
    }

    @Override
    public void verifyPurge(UUID userId, UUID adminUserId, String adminPassword, String evidence) {
        rejectOwnAccount(userId, adminUserId);
        userRepository.lockForAdminChange(List.of(adminUserId));
        requireActingAdmin(adminUserId);
        requireAdminPassword(adminUserId, adminPassword);
        if (evidence == null || evidence.isBlank() || evidence.length() > MAX_EVIDENCE_LENGTH) {
            throw new AdminOperationException("admin.user.purge.evidence.required");
        }
        if (purges.find(userId).isEmpty()) {
            throw new AdminUserNotFoundException();
        }
        LocalDateTime unresolvedBefore = purgeSettings.unresolvedBefore(LocalDateTime.now());
        int work = works.resolve(userId, unresolvedBefore);
        int uploads = files.resolveUnfinished(userId, unresolvedBefore);
        purges.retryNow(userId);
        audit(adminUserId, "VERIFY_PURGE", "user", userId.toString(),
                "work=" + work + ", uploads=" + uploads + ", evidence=" + evidence.strip());
    }

    private PurgeStatusResponse toPurgeStatus(AccountPurge task) {
        LocalDateTime unresolvedBefore = purgeSettings.unresolvedBefore(LocalDateTime.now());
        AccountWorkSummary work = works.summarize(task.userId(), unresolvedBefore);
        return new PurgeStatusResponse(task.userId(), task.origin().name(), task.state().name(), task.requestedAt(),
                task.completedAt(), task.pendingReason(),
                work.open() + files.countUnfinished(task.userId()),
                work.unresolved() + files.countUnresolved(task.userId(), unresolvedBefore));
    }

    /** Locks before the first read, so nothing checked here can change until the transaction ends. */
    private User lockAndLoadTarget(UUID id, UUID adminUserId) {
        rejectOwnAccount(id, adminUserId);
        userRepository.lockForAdminChange(List.of(id, adminUserId));
        requireActingAdmin(adminUserId);
        return userRepository.findById(id)
                .orElseThrow(() -> new AdminUserNotFoundException());
    }

    private void requireActingAdmin(UUID adminUserId) {
        boolean stillAdmin = userRepository.findById(adminUserId)
                .map(actor -> actor.getRole() == UserRole.ADMIN && actor.getStatus() == UserStatus.ACTIVE)
                .orElse(false);
        if (!stillAdmin) {
            throw new AdminOperationException(AdminOperationException.Reason.FORBIDDEN, "admin.user.actor.forbidden");
        }
    }

    private void rejectDeleted(User user) {
        if (user.getStatus() == UserStatus.DELETED) {
            throw new AdminOperationException("admin.user.deleted");
        }
    }

    /** A null version comes from an older client, which can only reach recoverable changes. */
    private void requireVersion(User user, Long expectedVersion) {
        if (expectedVersion != null && expectedVersion != user.getVersion()) {
            throw versionConflict();
        }
    }

    /** Accepts the version the deletion itself was based on, or the one it produced; anything older is stale. */
    private void requireReplayOfCurrentDeletion(User user, Long expectedVersion) {
        if (expectedVersion != null && expectedVersion != user.getVersion()
                && expectedVersion != user.getVersion() - 1) {
            throw versionConflict();
        }
    }

    private void requireConfirmedDeletedTarget(User user, Long expectedVersion) {
        if (expectedVersion == null) {
            throw new AdminOperationException("admin.user.confirmation.incomplete");
        }
        requireVersion(user, expectedVersion);
        if (user.getStatus() != UserStatus.DELETED) {
            throw new AdminOperationException(AdminOperationException.Reason.CONFLICT, "admin.user.not.deleted");
        }
    }

    private static AdminOperationException versionConflict() {
        return new AdminOperationException(AdminOperationException.Reason.CONFLICT, "admin.user.version.conflict");
    }

    /** A high-risk action must be re-authenticated; an administrator without a password cannot confirm it. */
    private void requireAdminPassword(UUID adminUserId, String password) {
        boolean confirmed = password != null && !password.isEmpty()
                && userCredentialRepository.findByUserIdAndType(adminUserId, CredentialType.PASSWORD)
                .map(credential -> passwordEncoder.matches(password, credential.getCredentialValue()))
                .orElse(false);
        if (!confirmed) {
            throw new AdminOperationException("admin.user.password.invalid");
        }
    }

    /** Stops an administrator from locking themselves out; two admins can still demote each other. */
    private void rejectOwnAccount(UUID id, UUID adminUserId) {
        if (id.equals(adminUserId)) {
            throw new AdminOperationException("admin.user.self.change");
        }
    }

    /**
     * The verified actor already is another active administrator, so this only guards the invariant if that
     * check changes. It must not lock: locks outside the ordered statement of lockForAdminChange can deadlock.
     */
    private void requireAnotherActiveAdmin(User target) {
        boolean targetIsActiveAdmin = target.getRole() == UserRole.ADMIN && target.getStatus() == UserStatus.ACTIVE;
        if (!targetIsActiveAdmin) {
            return;
        }
        boolean otherRemains = userRepository.findActiveAdminIds().stream()
                .anyMatch(adminId -> !adminId.equals(target.getId()));
        if (!otherRemains) {
            throw new AdminOperationException("admin.user.last.admin");
        }
    }

    private AdminUserResponse toListResponse(User u) {
        return AdminUserResponse.builder()
                .id(u.getId()).email(u.getEmail())
                .role(u.getRole().name()).status(u.getStatus().name())
                .authProvider(u.getAuthProvider().name())
                .emailVerified(u.isEmailVerified())
                .resumeCount(0).jobCount(0).conversationCount(0)
                .version(u.getVersion())
                .createdAt(u.getCreatedAt() != null ? u.getCreatedAt().toString() : null)
                .updatedAt(u.getUpdatedAt() != null ? u.getUpdatedAt().toString() : null)
                .build();
    }

    private AdminUserResponse toDetailResponse(User u) {
        UUID userId = u.getId();
        return AdminUserResponse.builder()
                .id(userId).email(u.getEmail())
                .role(u.getRole().name()).status(u.getStatus().name())
                .authProvider(u.getAuthProvider().name())
                .emailVerified(u.isEmailVerified())
                .resumeCount(resumeGroupRepository.countByUserId(userId))
                .jobCount(jobRepository.countByUserId(userId))
                .conversationCount(conversationRepository.countByUserId(userId))
                .version(u.getVersion())
                .createdAt(u.getCreatedAt() != null ? u.getCreatedAt().toString() : null)
                .updatedAt(u.getUpdatedAt() != null ? u.getUpdatedAt().toString() : null)
                .build();
    }

    private void audit(UUID adminUserId, String action, String targetType, String targetId, String details) {
        var log = AuditLog.builder()
                .id(UUID.randomUUID()).adminUserId(adminUserId)
                .action(action).targetType(targetType).targetId(targetId)
                .details(details).createdAt(LocalDateTime.now())
                .build();
        auditLogRepository.save(log);
    }
}
