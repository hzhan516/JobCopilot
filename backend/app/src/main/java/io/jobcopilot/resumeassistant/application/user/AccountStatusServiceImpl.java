package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.service.AccountStatusService;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/** Reads the committed account on every call so a suspension or role change takes effect on the next request. */
@Component
@RequiredArgsConstructor
public class AccountStatusServiceImpl implements AccountStatusService {

    private final UserRepository userRepository;

    @Override
    public Optional<String> activeRole(String userId) {
        try {
            return userRepository.findById(UUID.fromString(userId))
                    .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                    .map(user -> user.getRole().name());
        } catch (IllegalArgumentException malformedId) {
            return Optional.empty();
        }
    }
}
