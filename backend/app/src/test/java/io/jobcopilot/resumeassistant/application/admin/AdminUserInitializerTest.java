package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.domain.user.entity.User;
import io.jobcopilot.resumeassistant.domain.user.repository.UserCredentialRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserProfileRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionOperations;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import io.jobcopilot.resumeassistant.domain.user.service.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Admin bootstrap from environment variables")
class AdminUserInitializerTest {

    private final UserRepository users = mock(UserRepository.class);

    private ApplicationContextRunner runner() {
        when(users.save(any(User.class))).thenAnswer(call -> call.getArgument(0));
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(UserRepository.class, () -> users)
                .withBean(UserProfileRepository.class, () -> mock(UserProfileRepository.class))
                .withBean(UserCredentialRepository.class, () -> mock(UserCredentialRepository.class))
                .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
                .withBean(TransactionOperations.class, TransactionOperations::withoutTransaction)
                .withUserConfiguration(AdminUserInitializer.class);
    }

    @Test
    @DisplayName("ADMIN_EMAIL and ADMIN_PASSWORD seed the administrator")
    void seedsFromEnvironmentNames() {
        runner().withSystemProperties("ADMIN_EMAIL=root@example.com", "ADMIN_PASSWORD=Test-only-1")
                .run(context -> {
                    context.getBean(ApplicationRunner.class).run(new DefaultApplicationArguments());
                    verify(users).save(any(User.class));
                });
    }

    @Test
    @DisplayName("Startup fails when ADMIN_EMAIL is unset, so the system can never lack an administrator")
    void failsWithoutEmail() {
        runner().withSystemProperties("ADMIN_PASSWORD=Test-only-1").run(context -> assertThat(context)
                .hasFailed().getFailure().rootCause().hasMessageContaining("ADMIN_EMAIL"));
    }

    @Test
    @DisplayName("Startup fails when ADMIN_PASSWORD is empty")
    void failsWithoutPassword() {
        runner().withSystemProperties("ADMIN_EMAIL=root@example.com", "ADMIN_PASSWORD=  ")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessageContaining("ADMIN_PASSWORD"));
    }

    @Test
    @DisplayName("A replica that loses the race for the first administrator still starts")
    void toleratesAnotherInstanceCreatingTheAdministrator() {
        when(users.existsByEmail("root@example.com")).thenReturn(false, true);
        var runner = runner();
        when(users.save(any(User.class))).thenThrow(new DataIntegrityViolationException("users_email_key"));

        runner.withSystemProperties("ADMIN_EMAIL=root@example.com", "ADMIN_PASSWORD=Test-only-1")
                .run(context -> context.getBean(ApplicationRunner.class).run(new DefaultApplicationArguments()));
    }

    @Test
    @DisplayName("Any other integrity failure still stops startup")
    void doesNotHideOtherIntegrityFailures() {
        var runner = runner();
        when(users.save(any(User.class))).thenThrow(new DataIntegrityViolationException("something else"));

        runner.withSystemProperties("ADMIN_EMAIL=root@example.com", "ADMIN_PASSWORD=Test-only-1")
                .run(context -> assertThatThrownBy(() -> context.getBean(ApplicationRunner.class)
                        .run(new DefaultApplicationArguments()))
                        .isInstanceOf(DataIntegrityViolationException.class));
    }
}
