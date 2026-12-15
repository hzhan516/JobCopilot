package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.admin.repository.AuditLogRepository;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.types.enums.PurgeOrigin;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountDeletionException;
import io.jobcopilot.resumeassistant.domain.user.exception.PurgeUnavailableException;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Self-service account deletion")
class AccountDeletionServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountPurgeRepository purges = mock(AccountPurgeRepository.class);
    private final AuditLogRepository audit = mock(AuditLogRepository.class);
    private final AccountPurgeSettings settings = mock(AccountPurgeSettings.class);
    private final AccountDeletionService service = new AccountDeletionService(users, purges, audit, settings);
    private static final String TOKEN = "synthetic-progress-token";
    private final User user = User.create("Person@Example.com", OAuthProvider.EMAIL);

    AccountDeletionServiceTest() {
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @Test
    @DisplayName("A confirmed request is refused while purging is not enabled")
    void pausedForConfirmedRequests() {
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "  person@example.com ", TOKEN))
                .isInstanceOf(PurgeUnavailableException.class);
        verifyNoInteractions(purges, audit);
    }

    @Test
    @DisplayName("An enabled request records one task, its progress secret hashed, and one audit entry")
    void acceptsOnceEnabled() {
        when(settings.enabled()).thenReturn(true);
        when(purges.accept(user.getId(), PurgeOrigin.SELF)).thenReturn(true, false);

        service.deleteOwnAccount(user.getId(), "person@example.com", TOKEN);
        service.deleteOwnAccount(user.getId(), "person@example.com", TOKEN);

        verify(purges).attachProgressToken(eq(user.getId()), argThat(hash -> hash.length() == 64
                && !hash.contains(TOKEN)), any());
        verify(audit).save(any());
    }

    @Test
    @DisplayName("A wrong or missing confirmation is still reported as such")
    void refusesWrongEmail() {
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "other@example.com", TOKEN))
                .isInstanceOf(AccountDeletionException.class);
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), null, TOKEN))
                .isInstanceOf(AccountDeletionException.class);
    }

    @Test
    @DisplayName("Administrators cannot delete themselves")
    void administratorsCannotSelfDelete() {
        user.updateRole(UserRole.ADMIN);

        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "person@example.com", TOKEN))
                .isInstanceOf(AccountDeletionException.class);
    }
}
