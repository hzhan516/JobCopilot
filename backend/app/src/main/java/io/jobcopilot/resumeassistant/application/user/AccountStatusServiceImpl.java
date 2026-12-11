package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.service.AccountStatusService;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.types.enums.UserStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Reads the committed status on every call so a suspension takes effect on the next request. */
@Component
@RequiredArgsConstructor
public class AccountStatusServiceImpl implements AccountStatusService {

    private final UserRepository userRepository;

    @Override
    public boolean isActive(String userId) {
        try {
            return userRepository.findById(UUID.fromString(userId))
                    .map(user -> user.getStatus() == UserStatus.ACTIVE)
                    .orElse(false);
        } catch (IllegalArgumentException malformedId) {
            return false;
        }
    }
}
