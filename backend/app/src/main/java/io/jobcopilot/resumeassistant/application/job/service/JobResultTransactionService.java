package io.jobcopilot.resumeassistant.application.job.service;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.domain.job.entity.Job;
import io.jobcopilot.resumeassistant.domain.job.exception.JobException;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.job.valueobject.JobStatus;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.AiResultEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Encapsulates pure DB operations for job result processing.
 * HTTP calls (vector generation) must NOT happen inside this service.
 * 封装职位结果处理的纯数据库操作。HTTP 调用（向量生成）禁止在此服务内执行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class JobResultTransactionService {

    private final JobRepository jobRepository;
    private final JobDatasetSyncService jobDatasetSyncService;
    private final OperationalErrorRepository errorRepository;

    /**
     * Processes the AI result: updates job status and syncs to training dataset.
     * Returns true if the job was successfully marked COMPLETED.
     *
     * @param event AI result event
     * @return true if job status = COMPLETED after processing
     */
    @Transactional(timeout = 60) // dataset sync + save; 60s to accommodate batch-ish writes
    public boolean process(AiResultEvent event) {
        Job job = jobRepository.findById(event.referenceId()).orElse(null);
        if (job == null) {
            log.info("Discarding parse result for a deleted job: {}", event.referenceId());
            return false;
        }

        boolean completed = false;
        if ("COMPLETED".equals(event.status()) && event.data() != null) {
            if (job.getStatus() == JobStatus.COMPLETED) {
                // Redelivered after the commit: completing twice is illegal, but the vector may still be missing.
                return true;
            }
            try {
                job.markCompleted(jobDatasetSyncService.mapToParsedContent(event.data()));
            } catch (Exception e) {
                fail(job, "JOB_RESULT_INVALID", "Failed to deserialize AI result data");
                log.error("Deserialization error for job {}: ", event.referenceId(), e);
                return false;
            }
            jobDatasetSyncService.sync(job, event);
            completed = true;
        } else {
            fail(job, "JOB_PARSE_FAILED", event.errorMessage() != null
                    ? event.errorMessage()
                    : "Unknown AI processing error");
            return false;
        }
        jobRepository.save(job);
        log.info("Job {} updated to status {}", job.getId(), job.getStatus());
        return completed;
    }

    /**
     * Records a submission that never reached the queue. The job is reloaded
     * because earlier saves advanced its optimistic lock version.
     */
    @Transactional(timeout = 30)
    public void failSubmission(String jobId, String reason) {
        Job job = jobRepository.findById(jobId)
                .orElseThrow(() -> new JobException("job.not.found"));
        fail(job, "JOB_PUBLISH_FAILED", reason);
    }

    private void fail(Job job, String errorCode, String reason) {
        job.markFailed(reason);
        jobRepository.save(job);
        errorRepository.recordOnce(OperationalError.of(OperationalError.Source.JOB, errorCode,
                job.getId(), job.getId(), reason, LocalDateTime.now()));
    }
}
