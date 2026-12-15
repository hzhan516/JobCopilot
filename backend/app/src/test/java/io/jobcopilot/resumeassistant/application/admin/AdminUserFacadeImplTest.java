package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.application.user.AccountPurgeSettings;
import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import io.jobcopilot.resumeassistant.api.admin.dto.AdminUserListRequest;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminUserNotFoundException;
import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.admin.exception.AdminOperationException;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.entity.UserCredential;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;
import io.jobcopilot.resumeassistant.types.enums.CredentialType;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.common.PageResult;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import io.jobcopilot.resumeassistant.domain.shared.exception.LocalizedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** AdminUserFacadeImpl 单元测试 / Unit tests for admin user facade */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Admin User Facade Tests")
class AdminUserFacadeImplTest {

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    @Mock private UserRepository userRepository;
    @Mock private AccountPurgeRepository purges;
    @Mock private AccountWorkRepository works;
    @Mock private StoredFileRepository files;
    @Mock private AccountPurgeSettings purgeSettings;
    @Mock private UserCredentialRepository userCredentialRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private ResumeGroupRepository resumeGroupRepository;
    @Mock private JobRepository jobRepository;
    @Mock private ConversationRepository conversationRepository;
    @InjectMocks private AdminUserFacadeImpl facade;

    private User testUser;

    @BeforeEach
    void setUp() {
        testUser = User.create("user@test.com", OAuthProvider.EMAIL);
        User actor = User.create("actor@test.com", OAuthProvider.EMAIL);
        actor.updateRole(UserRole.ADMIN);
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(actor));
        when(auditLogRepository.save(any())).thenReturn(null);
        when(resumeGroupRepository.countByUserId(any())).thenReturn(0L);
        when(jobRepository.countByUserId(any())).thenReturn(0L);
        when(conversationRepository.countByUserId(any())).thenReturn(0L);
    }

    @Test
    @DisplayName("Should list users with pagination")
    void shouldListUsers() {
        when(userRepository.findAll(0, 20))
                .thenReturn(PageResult.of(List.of(testUser), 0, 20, 1));

        var result = facade.listUsers(new AdminUserListRequest(null, null, null, 0, 20));

        assertThat(result.content()).hasSize(1);
        assertThat(result.totalElements()).isEqualTo(1);
    }

    @Test
    @DisplayName("Should get user detail by ID")
    void shouldGetUserDetail() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));
        when(resumeGroupRepository.countByUserId(testUser.getId())).thenReturn(3L);
        when(jobRepository.countByUserId(testUser.getId())).thenReturn(5L);
        when(conversationRepository.countByUserId(testUser.getId())).thenReturn(2L);

        var result = facade.getUserDetail(USER_ID);

        assertThat(result.email()).isEqualTo("user@test.com");
        assertThat(result.role()).isEqualTo("JOB_SEEKER");
        assertThat(result.resumeCount()).isEqualTo(3L);
        assertThat(result.jobCount()).isEqualTo(5L);
        assertThat(result.conversationCount()).isEqualTo(2L);
    }

    @Test
    @DisplayName("Should not query cross-entity counts when listing users")
    void shouldNotQueryCountsWhenListingUsers() {
        when(userRepository.findAll(0, 20))
                .thenReturn(PageResult.of(List.of(testUser), 0, 20, 1));

        var result = facade.listUsers(new AdminUserListRequest(null, null, null, 0, 20));

        assertThat(result.content()).hasSize(1);
        assertThat(result.content().get(0).resumeCount()).isEqualTo(0L);
        assertThat(result.content().get(0).jobCount()).isEqualTo(0L);
        assertThat(result.content().get(0).conversationCount()).isEqualTo(0L);
        verify(resumeGroupRepository, never()).countByUserId(any());
        verify(jobRepository, never()).countByUserId(any());
        verify(conversationRepository, never()).countByUserId(any());
    }

    @Test
    @DisplayName("Should throw when user not found")
    void shouldThrowWhenUserNotFound() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> facade.getUserDetail(USER_ID))
                .isInstanceOf(AdminUserNotFoundException.class);
    }

    @Test
    @DisplayName("Should update user role")
    void shouldUpdateUserRole() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));
        when(userRepository.save(any())).thenReturn(testUser);

        var result = facade.updateUserRole(USER_ID, "ADMIN", ADMIN_ID, 0L);

        assertThat(result.role()).isEqualTo("ADMIN");
    }

    @Test
    @DisplayName("Should update user status")
    void shouldUpdateUserStatus() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));
        when(userRepository.save(any())).thenReturn(testUser);

        var result = facade.updateUserStatus(USER_ID, "SUSPENDED", ADMIN_ID, 0L);

        assertThat(result.status()).isEqualTo("SUSPENDED");
    }

    private static final String PASSWORD = "Admin-pass-1";

    private void adminKnowsPassword() {
        var credential = UserCredential.createPassword(ADMIN_ID, "hash");
        when(userCredentialRepository.findByUserIdAndType(ADMIN_ID, CredentialType.PASSWORD))
                .thenReturn(Optional.of(credential));
        when(passwordEncoder.matches(PASSWORD, "hash")).thenReturn(true);
    }

    @Test
    @DisplayName("First delete is soft: the account becomes DELETED and its data stays")
    void firstDeleteIsSoft() {
        adminKnowsPassword();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));
        when(userRepository.save(any())).thenReturn(testUser);

        facade.deleteUser(USER_ID, ADMIN_ID, PASSWORD, null);

        assertThat(testUser.getStatus()).isEqualTo(UserStatus.DELETED);
        verify(auditLogRepository).save(any());
    }

    @Test
    @DisplayName("Deleting an already deleted account changes nothing and writes no audit entry")
    void repeatedDeleteChangesNothing() {
        adminKnowsPassword();
        testUser.updateStatus(UserStatus.DELETED);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));

        facade.deleteUser(USER_ID, ADMIN_ID, PASSWORD, null);

        verify(userRepository, never()).save(any());
        verify(auditLogRepository, never()).save(any());
    }

    @Test
    @DisplayName("A version the caller no longer holds is reported as a conflict")
    void staleVersionIsRefused() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));

        assertThatThrownBy(() -> facade.updateUserStatus(USER_ID, "SUSPENDED", ADMIN_ID, 7L))
                .extracting("reason").isEqualTo(AdminOperationException.Reason.CONFLICT);
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Restore needs the version the administrator saw and returns the account suspended")
    void restoreNeedsVersionAndSuspends() {
        adminKnowsPassword();
        testUser.updateStatus(UserStatus.DELETED);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));
        when(userRepository.save(any())).thenReturn(testUser);

        assertThatThrownBy(() -> facade.restoreUser(USER_ID, ADMIN_ID, PASSWORD, null))
                .isInstanceOf(AdminOperationException.class);
        var restored = facade.restoreUser(USER_ID, ADMIN_ID, PASSWORD, 0L);

        assertThat(restored.status()).isEqualTo("SUSPENDED");
    }

    @Test
    @DisplayName("An actor who is no longer an active administrator changes nothing")
    void demotedActorIsForbidden() {
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(testUser));

        assertThatThrownBy(() -> facade.updateUserStatus(USER_ID, "SUSPENDED", ADMIN_ID, null))
                .extracting("reason").isEqualTo(AdminOperationException.Reason.FORBIDDEN);
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("A wrong or missing administrator password changes nothing")
    void wrongPasswordChangesNothing() {
        adminKnowsPassword();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(testUser));

        assertThatThrownBy(() -> facade.deleteUser(USER_ID, ADMIN_ID, "wrong", null))
                .isInstanceOf(AdminOperationException.class);
        assertThatThrownBy(() -> facade.deleteUser(USER_ID, ADMIN_ID, null, null))
                .isInstanceOf(AdminOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("An admin cannot suspend, demote or delete their own account")
    void rejectsChangesToOwnAccount() {
        assertThatThrownBy(() -> facade.updateUserStatus(ADMIN_ID, "SUSPENDED", ADMIN_ID, null))
                .isInstanceOf(LocalizedException.class);
        assertThatThrownBy(() -> facade.updateUserRole(ADMIN_ID, "JOB_SEEKER", ADMIN_ID, null))
                .isInstanceOf(LocalizedException.class);
        assertThatThrownBy(() -> facade.deleteUser(ADMIN_ID, ADMIN_ID, PASSWORD, null))
                .isInstanceOf(LocalizedException.class);
        verify(userRepository, never()).save(any());
    }

    private User activeAdmin() {
        User admin = User.create("root@test.com", OAuthProvider.EMAIL);
        admin.updateRole(UserRole.ADMIN);
        when(userRepository.findById(admin.getId())).thenReturn(Optional.of(admin));
        return admin;
    }

    @Test
    @DisplayName("Only password accounts can become administrators, because the admin portal has no Google login")
    void googleAccountCannotBecomeAdministrator() {
        User googleUser = User.create("g@test.com", OAuthProvider.GOOGLE);
        when(userRepository.findById(googleUser.getId())).thenReturn(Optional.of(googleUser));

        assertThatThrownBy(() -> facade.updateUserRole(googleUser.getId(), "ADMIN", ADMIN_ID, null))
                .isInstanceOf(AdminOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should refuse to demote, suspend or delete the last active administrator")
    void shouldKeepAtLeastOneActiveAdmin() {
        adminKnowsPassword();
        UUID lastAdmin = activeAdmin().getId();
        when(userRepository.findActiveAdminIds()).thenReturn(List.of(lastAdmin));

        assertThatThrownBy(() -> facade.updateUserRole(lastAdmin, "JOB_SEEKER", ADMIN_ID, null))
                .isInstanceOf(AdminOperationException.class);
        assertThatThrownBy(() -> facade.updateUserStatus(lastAdmin, "SUSPENDED", ADMIN_ID, null))
                .isInstanceOf(AdminOperationException.class);
        assertThatThrownBy(() -> facade.deleteUser(lastAdmin, ADMIN_ID, PASSWORD, null))
                .isInstanceOf(AdminOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should allow removing an administrator while another active one remains")
    void shouldAllowWhenAnotherAdminRemains() {
        UUID target = activeAdmin().getId();
        when(userRepository.findActiveAdminIds()).thenReturn(List.of(target, UUID.randomUUID()));
        when(userRepository.save(any())).thenAnswer(call -> call.getArgument(0));

        facade.updateUserStatus(target, "SUSPENDED", ADMIN_ID, null);

        verify(userRepository).save(any());
    }
}
