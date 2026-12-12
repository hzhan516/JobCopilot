package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.entity.UserCredential;
import io.jobcopilot.resumeassistant.domain.user.entity.UserProfile;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserProfileRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;
import io.jobcopilot.resumeassistant.types.enums.CredentialType;
import io.jobcopilot.resumeassistant.types.enums.OAuthProvider;
import io.jobcopilot.resumeassistant.types.enums.UserRole;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/** Creates the administrator on first startup; ADMIN_EMAIL and ADMIN_PASSWORD are mandatory. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminUserInitializer implements ApplicationRunner {

    @Value("${app.admin.email:}")
    private String adminEmail;

    @Value("${app.admin.password:}")
    private String adminPassword;

    private final UserRepository userRepository;
    private final UserProfileRepository userProfileRepository;
    private final UserCredentialRepository userCredentialRepository;
    private final PasswordEncoder passwordEncoder;
    private final TransactionOperations transaction;

    /** Refuses to start without credentials: an installation with no administrator cannot be maintained. */
    @PostConstruct
    void requireCredentials() {
        if (adminEmail == null || adminEmail.isBlank()) {
            throw new IllegalStateException("ADMIN_EMAIL must be set to a non-empty address");
        }
        if (adminPassword == null || adminPassword.isBlank()) {
            throw new IllegalStateException("ADMIN_PASSWORD must be set to a non-empty password");
        }
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            transaction.executeWithoutResult(status -> createIfMissing());
        } catch (DataIntegrityViolationException e) {
            // Replicas starting on an empty database all pass the existence check.
            if (!userRepository.existsByEmail(adminEmail)) {
                throw e;
            }
            log.info("Another instance created the administrator");
        }
    }

    private void createIfMissing() {
        if (userRepository.existsByEmail(adminEmail)) {
            log.info("Admin user already exists: {}", adminEmail);
            return;
        }
        User admin = User.create(adminEmail, OAuthProvider.EMAIL);
        admin.updateRole(UserRole.ADMIN);
        admin.verifyEmail();
        User savedAdmin = userRepository.save(admin);

        UserProfile profile = UserProfile.create(savedAdmin.getId());
        userProfileRepository.save(profile);

        UserCredential credential = UserCredential.createPassword(
                savedAdmin.getId(), passwordEncoder.encode(adminPassword));
        userCredentialRepository.save(credential);

        log.info("Admin user created: {}", adminEmail);
    }
}
