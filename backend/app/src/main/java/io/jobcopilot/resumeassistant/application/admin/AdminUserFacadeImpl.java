package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserListRequest;
import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserResponse;
import io.jobcopilot.resumeassistant.api.admin.facade.AdminUserFacade;
import io.jobcopilot.resumeassistant.application.user.AccountPurgeService;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminUserNotFoundException;
import io.jobcopilot.resumeassistant.domain.admin.entity.AuditLog;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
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
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@Transactional
public class AdminUserFacadeImpl implements AdminUserFacade {

    private final UserRepository userRepository;
    private final AccountPurgeService accountPurgeService;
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
    public AdminUserResponse updateUserRole(UUID id, String role, UUID adminUserId) {
        rejectOwnAccount(id, adminUserId);
        User user = userRepository.findById(id)
                .orElseThrow(() -> new AdminUserNotFoundException());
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
    public AdminUserResponse updateUserStatus(UUID id, String status, UUID adminUserId) {
        rejectOwnAccount(id, adminUserId);
        User user = userRepository.findById(id)
                .orElseThrow(() -> new AdminUserNotFoundException());
        UserStatus newStatus = UserStatus.valueOf(status);
        if (newStatus != UserStatus.ACTIVE) {
            requireAnotherActiveAdmin(user);
        }
        user.updateStatus(newStatus);
        var saved = userRepository.save(user);
        audit(adminUserId, "UPDATE_STATUS", "user", id.toString(), "status=" + status);
        return toListResponse(saved);
    }

    @Override
    public void deleteUser(UUID id, UUID adminUserId, String adminPassword) {
        rejectOwnAccount(id, adminUserId);
        requireAdminPassword(adminUserId, adminPassword);
        User user = userRepository.findById(id)
                .orElseThrow(() -> new AdminUserNotFoundException());
        if (user.getStatus() == UserStatus.DELETED) {
            accountPurgeService.purge(id);
            audit(adminUserId, "PURGE_USER", "user", id.toString(), null);
            return;
        }
        requireAnotherActiveAdmin(user);
        user.updateStatus(UserStatus.DELETED);
        userRepository.save(user);
        audit(adminUserId, "DELETE_USER", "user", id.toString(), null);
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
     * Runs inside the caller's transaction and locks the active administrators first, so concurrent changes
     * are serialized and the installation can never be left without one.
     */
    private void requireAnotherActiveAdmin(User target) {
        boolean targetIsActiveAdmin = target.getRole() == UserRole.ADMIN && target.getStatus() == UserStatus.ACTIVE;
        if (!targetIsActiveAdmin) {
            return;
        }
        boolean otherRemains = userRepository.lockActiveAdminIds().stream()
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
