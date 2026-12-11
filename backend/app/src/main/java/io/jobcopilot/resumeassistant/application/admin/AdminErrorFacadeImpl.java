package io.jobcopilot.resumeassistant.application.admin;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminErrorFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Component
@RequiredArgsConstructor
public class AdminErrorFacadeImpl implements AdminErrorFacade {

    static final int RETENTION_DAYS = 30;
    static final int MAX_RESULTS = 100;

    private final OperationalErrorRepository errorRepository;

    @Override
    public List<String> recentErrors() {
        return errorRepository.findSince(retentionCutoff(), MAX_RESULTS).stream()
                .map(AdminErrorFacadeImpl::format)
                .toList();
    }

    @Override
    public void purgeExpired() {
        errorRepository.deleteBefore(retentionCutoff());
    }

    private static LocalDateTime retentionCutoff() {
        return LocalDateTime.now().minusDays(RETENTION_DAYS);
    }

    private static String format(OperationalError error) {
        String time = error.occurredAt().truncatedTo(ChronoUnit.SECONDS)
                .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return "%s [%s] %s id=%s attempt=%s %s".formatted(time, error.source(), error.errorCode(),
                error.correlationId(), error.attemptId(), error.summary()).strip();
    }
}
