package io.jobcopilot.resumeassistant.application.embedding.service;

import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.stream.Stream;
import jakarta.annotation.PreDestroy;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import io.jobcopilot.resumeassistant.api.embedding.config.EmbeddingConfig;
import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import io.jobcopilot.resumeassistant.domain.embedding.entity.JobVector;
import io.jobcopilot.resumeassistant.domain.embedding.entity.ResumeVector;
import io.jobcopilot.resumeassistant.domain.embedding.port.VectorEmbeddingPort;
import io.jobcopilot.resumeassistant.domain.embedding.repository.JobVectorRepository;
import io.jobcopilot.resumeassistant.domain.embedding.repository.ResumeVectorRepository;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Synchronous embedding gateway that bridges domain write operations with the AI service.
 * The expensive HTTP call to the AI service happens outside any explicit transaction,
 * while the lightweight DB write is handled by the repository's implicit short transaction.
 * 同步嵌入网关，衔接领域写操作与 AI 服务。耗时的 HTTP 调用发生在显式事务外，轻量的 DB 写入由仓库的隐式短事务处理。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VectorApplicationService {

    private final ResumeVectorRepository resumeVectorRepository;
    private final JobVectorRepository jobVectorRepository;
    private final EmbeddingConfig embeddingConfig;
    private final VectorEmbeddingPort vectorEmbeddingPort;
    private final FailedVectorPersistenceService failedVectorPersistenceService;
    private final WorkPermitFacade permits;

    private static final long SHUTDOWN_WAIT_SECONDS = 30;
    private static final int LOCK_STRIPES = 64;

    private final ExecutorService background = Executors.newVirtualThreadPerTaskExecutor();
    // ponytail: orders embeddings of one entity within this replica only; across replicas the last write still
    // wins. Store the content version with the vector if that ever matters.
    private final ReentrantLock[] locks = Stream.generate(() -> new ReentrantLock(true))
            .limit(LOCK_STRIPES).toArray(ReentrantLock[]::new);

    /** Lets embeddings on their way finish, so that a redeploy leaves no permit open. */
    @PreDestroy
    public void close() {
        background.shutdown();
        try {
            if (!background.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("Shutting down with embeddings still running; their work permits stay open");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Validates dimension alignment, then persists the result. Dimension mismatches are treated as hard failures
     * to prevent silent corruption of the vector index.
     * 根据配置的模型校验维度一致性，然后持久化结果。维度不匹配被视为硬失败，以防止向量索引被静默污染
     *
     * @param referenceId Entity ID / 实体 ID
     * @param entityType  Entity type ("JOB" or "RESUME") / 实体类型
     * @param text        Text to embed / 待嵌入文本
     */
    public void generateAndSaveVector(String referenceId, String entityType, String text) {
        // Never inside the caller's transaction: the permit is committed on a connection of its own and must see
        // the row it is for, and a provider call must not keep the caller's connection waiting.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    background.execute(() -> generateInBackground(referenceId, entityType, text));
                }
            });
            return;
        }
        generateNow(referenceId, entityType, text);
    }

    private void generateInBackground(String referenceId, String entityType, String text) {
        try {
            generateNow(referenceId, entityType, text);
        } catch (RuntimeException e) {
            log.error("Background embedding failed: entityType={}, referenceId={}", entityType, referenceId, e);
        }
    }

    private void generateNow(String referenceId, String entityType, String text) {
        // Fair, so that waiting texts of one entity are embedded in the order they arrived.
        ReentrantLock lock = locks[Math.floorMod(referenceId.hashCode(), LOCK_STRIPES)];
        lock.lock();
        try {
            generateWithPermit(referenceId, entityType, text);
        } finally {
            lock.unlock();
        }
    }

    private void generateWithPermit(String referenceId, String entityType, String text) {
        boolean resume = isResumeEntity(entityType);
        // Held until the vector is written, so that a purge sees the text on its way to the provider.
        Optional<String> permit = permits.begin(null, resume ? referenceId : null, resume ? null : referenceId, null);
        if (permit.isEmpty()) {
            log.info("Not embedding for an account that is gone or being purged: entityType={}, referenceId={}",
                    entityType, referenceId);
            return;
        }
        try {
            embedAndSave(referenceId, entityType, text);
        } finally {
            permits.finish(permit.get());
        }
    }

    private void embedAndSave(String referenceId, String entityType, String text) {
        try {
            float[] embedding = vectorEmbeddingPort.generate(text);

            if (embedding.length != embeddingConfig.getDimension()) {
                log.error("向量维度不匹配: 期望 {}, 实际 {}。referenceId: {}, entityType: {}",
                        embeddingConfig.getDimension(), embedding.length,
                        referenceId, entityType);
                saveFailedVector(referenceId, entityType,
                        "Embedding dimension mismatch: expected " + embeddingConfig.getDimension()
                                + ", got " + embedding.length);
                return;
            }

            saveCompletedVector(referenceId, entityType, embedding);
            log.info("Vector generated and saved for {}: {}", entityType, referenceId);

        } catch (Exception e) {
            // Accepted while the text was at the provider: the refused write is the intended outcome, and there
            // is no failure to record.
            if (AccountRestrictedException.caused(e)) {
                log.info("Discarding an embedding of an account that is being purged: referenceId={}", referenceId, e);
                return;
            }
            log.error("向量生成失败: referenceId={}, entityType={}", referenceId, entityType, e);
            saveFailedVector(referenceId, entityType, e.getMessage());
        }
    }

    private void saveCompletedVector(String referenceId, String entityType, float[] embedding) {
        String id = UUID.randomUUID().toString();
        if (isResumeEntity(entityType)) {
            ResumeVector vector = ResumeVector.createCompleted(id, referenceId, embedding);
            resumeVectorRepository.save(vector);
            log.info("Saved COMPLETED resume vector for versionId: {}", referenceId);
        } else {
            JobVector vector = JobVector.createCompleted(
                    id, referenceId, embedding,
                    null, null, null, null, null,
                    embeddingConfig.getDefaultModelVersion()
            );
            jobVectorRepository.save(vector);
            log.info("Saved COMPLETED job vector for jobId: {}", referenceId);
        }
    }

    private void saveFailedVector(String referenceId, String entityType, String errorMessage) {
        failedVectorPersistenceService.saveFailedVector(referenceId, entityType, errorMessage);
    }

    private boolean isResumeEntity(String entityType) {
        return "RESUME".equalsIgnoreCase(entityType) || "RESUME_VECTOR".equalsIgnoreCase(entityType);
    }
}
