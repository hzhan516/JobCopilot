package io.jobcopilot.resumeassistant.application.shared.scheduler;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminErrorFacade;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes operational error events that are past their retention period. */
@Component
@RequiredArgsConstructor
public class OperationalErrorCleanupScheduler {

    private final AdminErrorFacade errorFacade;

    @Scheduled(cron = "${app.admin.errors.cleanup-cron:0 30 3 * * ?}")
    @SchedulerLock(name = "OperationalErrorCleanup", lockAtMostFor = "30m", lockAtLeastFor = "1m")
    public void cleanup() {
        errorFacade.purgeExpired();
    }
}
