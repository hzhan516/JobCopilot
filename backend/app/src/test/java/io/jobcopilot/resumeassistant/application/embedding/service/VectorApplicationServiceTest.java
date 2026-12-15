package io.jobcopilot.resumeassistant.application.embedding.service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Optional;
import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import io.jobcopilot.resumeassistant.api.embedding.config.EmbeddingConfig;
import io.jobcopilot.resumeassistant.domain.embedding.entity.JobVector;
import io.jobcopilot.resumeassistant.domain.embedding.entity.ResumeVector;
import io.jobcopilot.resumeassistant.domain.embedding.port.VectorEmbeddingPort;
import io.jobcopilot.resumeassistant.domain.embedding.repository.JobVectorRepository;
import io.jobcopilot.resumeassistant.domain.embedding.repository.ResumeVectorRepository;
import io.jobcopilot.resumeassistant.domain.embedding.valueobject.VectorStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * VectorApplicationService 单元测试
 * 向量应用服务单元测试
 * <p>
 * 测试向量生成与持久化的完整路径：
 * Tests the full vector generation and persistence path:
 * - 正常生成与保存
 * - Normal generation and save
 * - 维度不匹配降级
 * - Dimension mismatch fallback
 * - 异常降级到失败记录
 * - Exception fallback to failure record
 * - RESUME/JOB 实体分支
 * - RESUME/JOB entity branching
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Vector Application Service Tests")
class VectorApplicationServiceTest {

    @Mock
    private ResumeVectorRepository resumeVectorRepository;

    @Mock
    private JobVectorRepository jobVectorRepository;

    private final EmbeddingConfig embeddingConfig = new EmbeddingConfig() {
        @Override public int getDimension() { return EMBEDDING_DIMENSION; }
        @Override public String getDefaultModelVersion() { return "text-embedding-3-small"; }
    };

    @Mock
    private VectorEmbeddingPort vectorEmbeddingPort;

    @Mock
    private FailedVectorPersistenceService failedVectorPersistenceService;

    @Mock
    private WorkPermitFacade permits;

    private VectorApplicationService service;

    private static final int EMBEDDING_DIMENSION = 1536;

    @BeforeEach
    void setUp() {
        service = new VectorApplicationService(
                resumeVectorRepository,
                jobVectorRepository,
                embeddingConfig,
                vectorEmbeddingPort,
                failedVectorPersistenceService,
                permits);
        lenient().when(permits.begin(any(), any(), any(), any())).thenReturn(Optional.of("work"));
    }

    @Test
    @DisplayName("Nothing is sent for an entity whose account is gone or being purged")
    void refusedPermitSendsNothing() {
        when(permits.begin(any(), any(), any(), any())).thenReturn(Optional.empty());

        service.generateAndSaveVector("id", "JOB", "text");

        verifyNoInteractions(vectorEmbeddingPort, jobVectorRepository, failedVectorPersistenceService);
    }

    // ==================== 正常路径 ====================
    // ==================== Happy Path ====================

    @Test
    @DisplayName("Should generate and save resume vector")
    void shouldGenerateAndSaveResumeVector() {
        // 给定 / Given
        String referenceId = "resume-version-123";
        String text = "Software Engineer with 5 years experience";
        float[] embedding = new float[EMBEDDING_DIMENSION];
        when(vectorEmbeddingPort.generate(text)).thenReturn(embedding);

        // 当 / When
        service.generateAndSaveVector(referenceId, "RESUME", text);

        // 那么 / Then
        ArgumentCaptor<ResumeVector> captor = ArgumentCaptor.forClass(ResumeVector.class);
        verify(resumeVectorRepository).save(captor.capture());
        assertThat(captor.getValue().getResumeVersionId()).isEqualTo(referenceId);
        assertThat(captor.getValue().getEmbedding()).isEqualTo(embedding);
        assertThat(captor.getValue().getStatus()).isEqualTo(VectorStatus.COMPLETED);
    }

    @Test
    @DisplayName("Should generate and save job vector")
    void shouldGenerateAndSaveJobVector() {
        // 给定 / Given
        String referenceId = "job-456";
        String text = "Senior Java Developer position";
        float[] embedding = new float[EMBEDDING_DIMENSION];
        when(vectorEmbeddingPort.generate(text)).thenReturn(embedding);

        // 当 / When
        service.generateAndSaveVector(referenceId, "JOB", text);

        // 那么 / Then
        ArgumentCaptor<JobVector> captor = ArgumentCaptor.forClass(JobVector.class);
        verify(jobVectorRepository).save(captor.capture());
        assertThat(captor.getValue().getJobId()).isEqualTo(referenceId);
        assertThat(captor.getValue().getStatus()).isEqualTo(VectorStatus.COMPLETED);
    }

    @Test
    @DisplayName("Should handle RESUME_VECTOR entity type as resume")
    void shouldHandleResumeVectorEntityTypeAsResume() {
        // 给定 / Given
        float[] embedding = new float[EMBEDDING_DIMENSION];
        when(vectorEmbeddingPort.generate(anyString())).thenReturn(embedding);

        // 当 / When
        service.generateAndSaveVector("id", "RESUME_VECTOR", "text");

        // 那么 / Then — should save to resume repository
        verify(resumeVectorRepository).save(any(ResumeVector.class));
        verify(jobVectorRepository, never()).save(any(JobVector.class));
    }

    // ==================== 异常路径 ====================
    // ==================== Exception Path ====================

    @Test
    @DisplayName("Should save failed vector on dimension mismatch")
    void shouldSaveFailedVectorOnDimensionMismatch() {
        // 给定 / Given
        float[] shortEmbedding = new float[768]; // wrong dimension
        when(vectorEmbeddingPort.generate(anyString())).thenReturn(shortEmbedding);

        // 当 / When
        service.generateAndSaveVector("id", "RESUME", "text");

        // 那么 / Then — should NOT save to normal repository, should call failed persistence
        verify(resumeVectorRepository, never()).save(any());
        verify(failedVectorPersistenceService).saveFailedVector(
                eq("id"), eq("RESUME"), contains("dimension mismatch"));
    }

    @Test
    @DisplayName("Should save failed vector on embedding generation exception")
    void shouldSaveFailedVectorOnEmbeddingGenerationException() {
        // 给定 / Given
        RuntimeException exception = new RuntimeException("AI service timeout");
        when(vectorEmbeddingPort.generate(anyString())).thenThrow(exception);

        // 当 / When
        service.generateAndSaveVector("id", "JOB", "text");

        // 那么 / Then
        verify(jobVectorRepository, never()).save(any());
        verify(failedVectorPersistenceService).saveFailedVector(
                eq("id"), eq("JOB"), eq("AI service timeout"));
    }

    @Test
    @DisplayName("Should handle null exception message")
    void shouldHandleNullExceptionMessage() {
        // 给定 / Given
        when(vectorEmbeddingPort.generate(anyString()))
                .thenThrow(new RuntimeException((String) null));

        // 当 / When
        service.generateAndSaveVector("id", "RESUME", "text");

        // 那么 / Then
        verify(failedVectorPersistenceService).saveFailedVector(
                eq("id"), eq("RESUME"), isNull());
    }

    @Test
    @DisplayName("Inside a transaction, generation waits for the commit and leaves the caller's thread")
    void generationInsideATransactionWaitsForTheCommit() {
        when(permits.begin(any(), any(), any(), any())).thenReturn(Optional.empty());
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.generateAndSaveVector("8c1d3c0e-2f0e-4f7e-9a52-3a9e2a1f6b10", "RESUME", "# Resume");
            verifyNoInteractions(permits);

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(synchronization -> synchronization.afterCommit());

            verify(permits, timeout(5_000)).begin(any(), any(), any(), any());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("Two texts of one entity are embedded in turn, so the older never overwrites the newer")
    void embeddingsOfOneEntityDoNotOverlap() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(vectorEmbeddingPort.generate("older")).thenAnswer(call -> {
            release.await(5, TimeUnit.SECONDS);
            return new float[EMBEDDING_DIMENSION];
        });
        when(vectorEmbeddingPort.generate("newer")).thenReturn(new float[EMBEDDING_DIMENSION]);
        Thread older = Thread.ofVirtual().start(() -> service.generateAndSaveVector("id", "RESUME", "older"));
        verify(vectorEmbeddingPort, timeout(5_000)).generate("older");
        Thread newer = Thread.ofVirtual().start(() -> service.generateAndSaveVector("id", "RESUME", "newer"));

        verify(vectorEmbeddingPort, after(300).never()).generate("newer");

        release.countDown();
        older.join();
        newer.join();
        verify(vectorEmbeddingPort).generate("newer");
    }

    @Test
    @DisplayName("Shutting down waits for an embedding still on its way, so its permit is not left open")
    void shutdownWaitsForBackgroundEmbeddings() {
        when(vectorEmbeddingPort.generate("text")).thenAnswer(call -> {
            Thread.sleep(300);
            return new float[EMBEDDING_DIMENSION];
        });
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.generateAndSaveVector("id", "RESUME", "text");
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(synchronization -> synchronization.afterCommit());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }

        service.close();

        verify(permits).finish("work");
    }
}
