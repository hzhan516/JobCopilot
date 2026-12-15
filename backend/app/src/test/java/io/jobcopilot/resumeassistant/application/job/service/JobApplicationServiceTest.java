package io.jobcopilot.resumeassistant.application.job.service;

import io.jobcopilot.resumeassistant.api.job.dto.request.JobScoreRequest;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import io.jobcopilot.resumeassistant.domain.job.valueobject.JobStatus;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.api.job.dto.request.SubmitJobRequest;
import io.jobcopilot.resumeassistant.api.job.dto.response.JobResponse;
import io.jobcopilot.resumeassistant.domain.embedding.port.VectorGenerationPort;
import io.jobcopilot.resumeassistant.domain.job.port.AiScoringPort;
import io.jobcopilot.resumeassistant.domain.job.entity.Job;
import io.jobcopilot.resumeassistant.domain.job.exception.JobException;
import io.jobcopilot.resumeassistant.domain.job.repository.JobRepository;
import io.jobcopilot.resumeassistant.domain.job.repository.JobScoreRepository;
import io.jobcopilot.resumeassistant.domain.job.service.VectorSimilarityService;
import io.jobcopilot.resumeassistant.domain.job.valueobject.ParsedJobContent;
import io.jobcopilot.resumeassistant.domain.matching.repository.JobDatasetRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeVersionRepository;
import io.jobcopilot.resumeassistant.domain.resume.service.VectorGenerationService;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.AiResultEvent;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.JobParseCommand;
import io.jobcopilot.resumeassistant.domain.shared.port.AiMessagePublisherPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 职位应用服务单元测试 / Job application service unit tests
 */
class JobApplicationServiceTest {

    @Mock
    private JobRepository jobRepository;

    @Mock
    private JobScoreRepository jobScoreRepository;

    @Mock
    private ResumeVersionRepository resumeVersionRepository;

    @Mock
    private ResumeGroupRepository resumeGroupRepository;

    @Mock
    private JobDatasetRepository jobDatasetRepository;

    @Mock
    private AiMessagePublisherPort aiMessagePublisherPort;

    @Mock
    private VectorGenerationPort vectorFacade;

    @Mock
    private VectorSimilarityService vectorSimilarityService;

    @Mock
    private AiScoringPort aiScoringPort;

    @Mock
    private WorkPermitFacade permits;

    private JobApplicationService jobApplicationService;

    // 准备 / Given
    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        JobDatasetSyncService datasetSyncService = new JobDatasetSyncService(jobDatasetRepository);
        JobAccessControl accessControl = new JobAccessControl(jobRepository);
        JobSubmissionService submissionService = new JobSubmissionService(jobRepository);
        JobResultTransactionService resultTransactionService =
                new JobResultTransactionService(jobRepository, datasetSyncService,
                        mock(OperationalErrorRepository.class));
        JobScoringContextLoader contextLoader = new JobScoringContextLoader(
                jobRepository, resumeVersionRepository, resumeGroupRepository);
        JobScoringResultSaver resultSaver = new JobScoringResultSaver(jobScoreRepository);
        jobApplicationService = new JobApplicationService(
                jobRepository, jobScoreRepository, aiMessagePublisherPort,
                new VectorGenerationService(vectorFacade), vectorSimilarityService, aiScoringPort,
                datasetSyncService, contextLoader, resultSaver, accessControl,
                submissionService, resultTransactionService, permits);
    }

    @Test
    @DisplayName("Scoring sends nothing for an account that is refused a work permit")
    void scoreJob_RefusedPermit_SendsNothing() {
        JobScoringContextLoader loader = mock(JobScoringContextLoader.class);
        JobApplicationService service = new JobApplicationService(jobRepository, jobScoreRepository,
                aiMessagePublisherPort, new VectorGenerationService(vectorFacade), vectorSimilarityService,
                aiScoringPort, null, loader, null, null, null, null, permits);
        when(permits.begin(anyString(), anyString(), anyString(), isNull())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.scoreJob("job", UUID.randomUUID(), new JobScoreRequest("version")))
                .isInstanceOf(AccountRestrictedException.class);
        verifyNoInteractions(aiScoringPort);
    }

    @Test
    @DisplayName("Should persist job to repository on submit")
    void submitJob_SavesJob() {
        // 准备 / Given
        UUID userId = UUID.randomUUID();
        String url = "http://example.com/job";
        SubmitJobRequest request = new SubmitJobRequest(url, false, null);

        Job job = Job.create(userId, url, false);
        doNothing().when(jobRepository).save(any(Job.class));

        // 执行 / When
        jobApplicationService.submitJob(userId, request);

        // 验证 / Then
        verify(jobRepository, times(2)).save(any(Job.class));
    }

    @Test
    @DisplayName("A job whose parse request cannot be published is stored as failed")
    void submitJob_PublishFailureFailsReloadedJob() {
        UUID userId = UUID.randomUUID();
        Job reloaded = Job.create(userId, "http://example.com/job", false);
        when(jobRepository.findById(anyString())).thenReturn(java.util.Optional.of(reloaded));
        doThrow(new RuntimeException("broker down")).when(aiMessagePublisherPort).sendJobForParsing(any());

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> jobApplicationService
                .submitJob(userId, new SubmitJobRequest("http://example.com/job", false, null)));

        org.junit.jupiter.api.Assertions.assertEquals("FAILED", reloaded.getStatus().name());
    }

    @Test
    @DisplayName("Should publish parse event to MQ on submit")
    void submitJob_PublishesParseEvent() {
        // 准备 / Given
        UUID userId = UUID.randomUUID();
        String url = "http://example.com/job";
        SubmitJobRequest request = new SubmitJobRequest(url, false, null);

        Job job = Job.create(userId, url, false);
        doNothing().when(jobRepository).save(any(Job.class));

        // 执行 / When
        jobApplicationService.submitJob(userId, request);

        // 验证 / Then
        verify(aiMessagePublisherPort, times(1)).sendJobForParsing(any(JobParseCommand.class));
    }

    @Test
    @DisplayName("Should return correct DTO with PARSING status on submit")
    void submitJob_ReturnsCorrectDto() {
        // 准备 / Given
        UUID userId = UUID.randomUUID();
        String url = "http://example.com/job";
        SubmitJobRequest request = new SubmitJobRequest(url, false, null);

        Job job = Job.create(userId, url, false);
        doNothing().when(jobRepository).save(any(Job.class));

        // 执行 / When
        JobResponse response = jobApplicationService.submitJob(userId, request);

        // 验证 / Then
        assertNotNull(response);
        assertEquals(userId.toString(), response.userId());
        assertEquals("PARSING", response.status());
    }

    @Test
    @DisplayName("Should handlejobprocessresult success triggersvectorgen / 应handlejobprocessresult success triggersvectorgen")
    void handleJobProcessResult_Success_TriggersVectorGen() {
        // 准备 / Given
        String jobId = UUID.randomUUID().toString();
        Job job = Job.create(UUID.randomUUID(), "http://example.com/job", false);
        job.markScraping();
        job.markParsing();
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));

        Map<String, Object> mockParsedData = Map.of(
                "title", "Software Engineer",
                "company", "Tech Corp",
                "salary", "100K-150K",
                "location", "Remote",
                "description", "A great job",
                "requirements", List.of("Java", "Spring")
        );

        AiResultEvent event = new AiResultEvent(jobId, "JOB_PARSE", "COMPLETED", mockParsedData, null, "JOB");
        // 执行 / When
        jobApplicationService.handleJobProcessResult(event);

        // 验证 / Then
        assertEquals("COMPLETED", job.getStatus().name());
        assertNotNull(job.getParsedContent());
        assertEquals("Software Engineer", job.getParsedContent().title());

        verify(jobRepository, times(1)).save(job);
        verify(vectorFacade, times(1)).generateAndSaveVector(anyString(), eq("JOB"), anyString());
    }

    @Test
    @DisplayName("Should succeed at getjob / 应成功getjob")
    void getJob_Success() {
        // 准备 / Given
        String jobId = "job123";
        UUID userId = UUID.randomUUID();
        Job job = Job.create(userId, "http://example.com", false);

        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));

        // 执行 / When
        JobResponse response = jobApplicationService.getJob(jobId, userId);

        // 验证 / Then
        assertNotNull(response);
        assertEquals(userId.toString(), response.userId());
    }

    @Test
    @DisplayName("Should getjob notfound throwsexception / 应getjob notfound throwsexception")
    void getJob_NotFound_ThrowsException() {
        // 准备 / Given
        when(jobRepository.findById(anyString())).thenReturn(Optional.empty());

        // 执行与验证 / When & Then
        JobException exception = assertThrows(JobException.class, () -> {
            jobApplicationService.getJob("invalid-id", UUID.randomUUID());
        });
        assertEquals("job.not.found", exception.getMessageKey());
    }

    @Test
    @DisplayName("Should getjob wronguser throwsexception / 应getjob wronguser throwsexception")
    void getJob_WrongUser_ThrowsException() {
        // 准备 / Given
        Job job = Job.create(UUID.randomUUID(), "http://example.com", false);
        when(jobRepository.findById("job123")).thenReturn(Optional.of(job));

        // 执行与验证 / When & Then
        JobException exception = assertThrows(JobException.class, () -> {
            jobApplicationService.getJob("job123", UUID.randomUUID());
        });
        assertEquals("access.denied", exception.getMessageKey());
    }

    @Test
    @DisplayName("Should deletejob success hidesjob / 应deletejob success hidesjob")
    void deleteJob_Success_HidesJob() {
        // 准备 / Given
        String jobId = "job123";
        UUID userId = UUID.randomUUID();
        Job job = Job.create(userId, "http://example.com", false);

        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));
        doNothing().when(jobRepository).save(any(Job.class));

        // 执行 / When
        jobApplicationService.deleteJob(jobId, userId);

        // 验证 / Then
        assertTrue(job.isHidden());
        assertNotNull(job.getHiddenAt());
        verify(jobRepository).save(job);
    }

    @Test
    @DisplayName("Should deletejob wronguser throwsexception / 应deletejob wronguser throwsexception")
    void deleteJob_WrongUser_ThrowsException() {
        // 准备 / Given
        String jobId = "job123";
        Job job = Job.create(UUID.randomUUID(), "http://example.com", false);
        when(jobRepository.findById(jobId)).thenReturn(Optional.of(job));

        // 执行与验证 / When & Then
        JobException exception = assertThrows(JobException.class, () -> {
            jobApplicationService.deleteJob(jobId, UUID.randomUUID());
        });
        assertEquals("access.denied", exception.getMessageKey());
        verify(jobRepository, never()).save(any(Job.class));
    }

    private static final String DONE_JOB_ID = "00000000-0000-0000-0000-000000000001";

    @Test
    void handleJobProcessResult_discardsAResultForADeletedJob() {
        when(jobRepository.findById("gone")).thenReturn(Optional.empty());

        jobApplicationService.handleJobProcessResult(
                new AiResultEvent("gone", "JOB_PARSE", "COMPLETED", Map.of(), null, null));

        verify(jobRepository, never()).save(any(Job.class));
    }

    @Test
    void handleJobProcessResult_acceptsARedeliveredResultForACompletedJob() {
        Job job = mock(Job.class);
        when(job.getStatus()).thenReturn(JobStatus.COMPLETED);
        when(jobRepository.findById(DONE_JOB_ID)).thenReturn(Optional.of(job));

        jobApplicationService.handleJobProcessResult(new AiResultEvent(DONE_JOB_ID, "JOB_PARSE", "COMPLETED",
                Map.of("title", "Engineer", "requirements", List.of()), null, null));

        verify(job, never()).markCompleted(any());
        verify(jobRepository, never()).save(any(Job.class));
    }
}

