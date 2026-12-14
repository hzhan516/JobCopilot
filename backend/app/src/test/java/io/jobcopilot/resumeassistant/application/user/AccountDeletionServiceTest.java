package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountDeletionException;
import io.jobcopilot.resumeassistant.domain.user.exception.PurgeUnavailableException;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Self-service account deletion")
class AccountDeletionServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountDeletionService service = new AccountDeletionService(users);
    private final User user = User.create("Person@Example.com", OAuthProvider.EMAIL);

    AccountDeletionServiceTest() {
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @Test
    @DisplayName("A confirmed request is refused while permanent deletion is paused")
    void pausedForConfirmedRequests() {
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "  person@example.com "))
                .isInstanceOf(PurgeUnavailableException.class);
    }

    @Test
    @DisplayName("A wrong or missing confirmation is still reported as such")
    void refusesWrongEmail() {
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "other@example.com"))
                .isInstanceOf(AccountDeletionException.class);
        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), null))
                .isInstanceOf(AccountDeletionException.class);
    }

    @Test
    @DisplayName("Administrators cannot delete themselves")
    void administratorsCannotSelfDelete() {
        user.updateRole(UserRole.ADMIN);

        assertThatThrownBy(() -> service.deleteOwnAccount(user.getId(), "person@example.com"))
                .isInstanceOf(AccountDeletionException.class);
    }
}
