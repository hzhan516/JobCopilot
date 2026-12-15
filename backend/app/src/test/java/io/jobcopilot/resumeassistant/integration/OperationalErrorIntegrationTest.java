package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.api.admin.facade.AdminErrorFacade;
import io.jobcopilot.resumeassistant.api.job.facade.JobFacade;
import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.domain.job.entity.Job;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.job.valueobject.JobStatus;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.AiResultEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Operational Error Integration Tests")
class OperationalErrorIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private AdminErrorFacade errorFacade;
    @Autowired
    private OperationalErrorRepository errorRepository;
    @Autowired
    private JobFacade jobFacade;
    @Autowired
    private JobRepository jobRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM operational_error_events");
    }

    @Test
    @DisplayName("A failed job result is committed with one event even when re-delivered")
    void failedJobIsRecordedOnce() {
        Job job = Job.create(UUID.randomUUID(), "https://example.com/job", false);
        job.markScraping();
        job.markParsing();
        jobRepository.save(job);
        AiResultEvent failure = new AiResultEvent(job.getId(), null, "FAILED", null, "scrape blocked",
                null, null, null, null);

        jobFacade.handleJobProcessResult(failure);
        jobFacade.handleJobProcessResult(failure);

        assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(errorFacade.recentErrors()).singleElement().asString()
                .contains("[JOB]", "JOB_PARSE_FAILED", job.getId(), "scrape blocked");
    }

    @Test
    @DisplayName("Each AI reply attempt is kept and events past retention are hidden and purged")
    void attemptsAreKeptWithinRetention() {
        record("old", LocalDateTime.now().minusDays(31));
        record("first", LocalDateTime.now().minusMinutes(1));
        record("second", LocalDateTime.now());

        assertThat(errorFacade.recentErrors()).hasSize(2);
        assertThat(errorFacade.recentErrors().getFirst()).contains("second");

        errorFacade.purgeExpired();

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM operational_error_events", Long.class))
                .isEqualTo(2);
    }

    private void record(String attemptId, LocalDateTime occurredAt) {
        errorRepository.recordOnce(OperationalError.of(OperationalError.Source.AI_REPLY, "TIMEOUT",
                "conversation", attemptId, "AI reply failed", occurredAt));
    }
}
