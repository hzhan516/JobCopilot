package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminErrorFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Component
public class AdminErrorFacadeImpl implements AdminErrorFacade {

    private final OperationalErrorRepository errorRepository;
    private final int retentionDays;
    private final int maxResults;

    public AdminErrorFacadeImpl(OperationalErrorRepository errorRepository,
                                @Value("${app.admin.errors.retention-days:30}") int retentionDays,
                                @Value("${app.admin.errors.max-results:100}") int maxResults) {
        if (retentionDays < 1) {
            throw new IllegalArgumentException("app.admin.errors.retention-days must be at least 1");
        }
        if (maxResults < 1) {
            throw new IllegalArgumentException("app.admin.errors.max-results must be at least 1");
        }
        this.errorRepository = errorRepository;
        this.retentionDays = retentionDays;
        this.maxResults = maxResults;
    }

    @Override
    public List<String> recentErrors() {
        return errorRepository.findSince(retentionCutoff(), maxResults).stream()
                .map(AdminErrorFacadeImpl::format)
                .toList();
    }

    @Override
    public void purgeExpired() {
        errorRepository.deleteBefore(retentionCutoff());
    }

    private LocalDateTime retentionCutoff() {
        return LocalDateTime.now().minusDays(retentionDays);
    }

    private static String format(OperationalError error) {
        String time = error.occurredAt().truncatedTo(ChronoUnit.SECONDS)
                .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return "%s [%s] %s id=%s attempt=%s %s".formatted(time, error.source(), error.errorCode(),
                error.correlationId(), error.attemptId(), error.summary()).strip();
    }
}
