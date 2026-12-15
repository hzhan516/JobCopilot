package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Account status check for issued tokens")
class AccountStatusServiceImplTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountStatusServiceImpl service = new AccountStatusServiceImpl(users);

    @Test
    @DisplayName("Only an existing ACTIVE account is active")
    void onlyActiveAccountsPass() {
        User user = User.create("a@example.com", OAuthProvider.EMAIL);
        when(users.findById(any(UUID.class))).thenReturn(Optional.of(user));
        assertThat(service.activeRole(UUID.randomUUID().toString())).contains("JOB_SEEKER");

        user.updateRole(UserRole.ADMIN);
        assertThat(service.activeRole(UUID.randomUUID().toString())).contains("ADMIN");

        user.updateStatus(UserStatus.SUSPENDED);
        assertThat(service.activeRole(UUID.randomUUID().toString())).isEmpty();
        user.updateStatus(UserStatus.DELETED);
        assertThat(service.activeRole(UUID.randomUUID().toString())).isEmpty();
    }

    @Test
    @DisplayName("Missing accounts and malformed ids are not active")
    void missingOrMalformedIsInactive() {
        when(users.findById(any(UUID.class))).thenReturn(Optional.empty());

        assertThat(service.activeRole(UUID.randomUUID().toString())).isEmpty();
        assertThat(service.activeRole("not-a-uuid")).isEmpty();
    }
}
