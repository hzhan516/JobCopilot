package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.facade.AccountFacade;
import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountDeletionException;
import io.jobcopilot.resumeassistant.domain.user.exception.PurgeUnavailableException;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountDeletionService implements AccountFacade {

    private final UserRepository userRepository;

    @Override
    @Transactional(readOnly = true)
    public void deleteOwnAccount(UUID userId, String emailConfirmation) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AccountDeletionException("account.delete.not.found"));
        // Administrators are removed by another administrator, which also keeps one always available.
        if (user.getRole() == UserRole.ADMIN) {
            throw new AccountDeletionException("account.delete.admin.forbidden");
        }
        if (!matches(user.getEmail(), emailConfirmation)) {
            throw new AccountDeletionException("account.delete.email.mismatch");
        }
        // Paused until the cleanup checks of permanent deletion pass; then call AccountPurgeService here again.
        throw new PurgeUnavailableException();
    }

    private static boolean matches(String email, String typed) {
        return typed != null && email.strip().toLowerCase(Locale.ROOT).equals(typed.strip().toLowerCase(Locale.ROOT));
    }
}
