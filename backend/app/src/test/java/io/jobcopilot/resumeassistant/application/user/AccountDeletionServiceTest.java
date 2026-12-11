package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountDeletionException;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Self-service account deletion")
class AccountDeletionServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountPurgeService purge = mock(AccountPurgeService.class);
    private final AccountDeletionService service = new AccountDeletionService(users, purge);
    private final User user = User.create("Person@Example.com", OAuthProvider.EMAIL);

    AccountDeletionServiceTest() {
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @Test
    @DisplayName("Deletes when the typed email matches, ignoring case and surrounding spaces")
    void deletesOnMatchingEmail() {
        service.deleteOwnAccount(user.getId(), "  person@example.com ");

        verify(purge).purge(user.getId());
    }

    @Test
    @DisplayName("Refuses a wrong or missing confirmation and deletes nothing")
    void refusesWrongEmail() {
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "other@example.com"))
                .isInstanceOf(AccountDeletionException.class);
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), null))
                .isInstanceOf(AccountDeletionException.class);
        verify(purge, never()).purge(any());
    }

    @Test
    @DisplayName("Administrators cannot delete themselves")
    void administratorsCannotSelfDelete() {
        user.updateRole(UserRole.ADMIN);

        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "person@example.com"))
                .isInstanceOf(AccountDeletionException.class);
        verify(purge, never()).purge(any());
    }
}
