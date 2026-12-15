package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Error history limits come from configuration")
class AdminErrorFacadeImplTest {

    private final OperationalErrorRepository repository = mock(OperationalErrorRepository.class);

    @Test
    @DisplayName("The configured retention and result limit reach the repository")
    void usesConfiguredLimits() {
        when(repository.findSince(any(LocalDateTime.class), anyInt())).thenReturn(List.of());
        AdminErrorFacadeImpl facade = new AdminErrorFacadeImpl(repository, 7, 25);

        facade.recentErrors();
        facade.purgeExpired();

        ArgumentCaptor<LocalDateTime> since = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).findSince(since.capture(), org.mockito.ArgumentMatchers.eq(25));
        assertThat(Duration.between(since.getValue(), LocalDateTime.now()))
                .isBetween(Duration.ofDays(7).minusMinutes(1), Duration.ofDays(7).plusMinutes(1));
        ArgumentCaptor<LocalDateTime> before = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).deleteBefore(before.capture());
        assertThat(before.getValue()).isBefore(LocalDateTime.now().minusDays(6));
    }

    @Test
    @DisplayName("Non-positive limits are rejected at startup")
    void rejectsNonPositiveLimits() {
        assertThatThrownBy(() -> new AdminErrorFacadeImpl(repository, 0, 25))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("retention");
        assertThatThrownBy(() -> new AdminErrorFacadeImpl(repository, 7, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-results");
    }
}
