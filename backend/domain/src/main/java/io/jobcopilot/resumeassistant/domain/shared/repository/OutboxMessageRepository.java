package io.jobcopilot.resumeassistant.domain.shared.repository;

import io.jobcopilot.resumeassistant.domain.shared.entity.OutboxMessage;
import io.jobcopilot.resumeassistant.types.enums.OutboxStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Outbox 消息仓储接口
 * Outbox message repository interface
 */
public interface OutboxMessageRepository {

    /**
     * 保存 Outbox 消息
     * Save outbox message
     */
    OutboxMessage save(OutboxMessage message);

    Optional<OutboxMessage> findById(String id);

    /** Claims a due message in one conditional update. @return false when somebody else holds or finished it */
    boolean tryClaim(String id, String claimId, String workerId, LocalDateTime now);

    /** Writes the message's new state only while {@code claimId} is still its current claim. */
    boolean finishClaim(OutboxMessage message, String claimId);

    /** Puts a still-pending message off without spending one of its attempts. */
    void postpone(String id, LocalDateTime nextAttemptAt);

    List<OutboxMessage> findDueForDelivery(LocalDateTime now, int limit);

    List<OutboxMessage> findStaleProcessing(LocalDateTime cutoff, int limit);

    /**
     * 根据状态查询消息
     * Find messages by status
     */
    List<OutboxMessage> findByStatus(OutboxStatus status);

    /**
     * 删除指定状态且发送时间早于 cutoff 的消息
     * Delete messages with given status and sent before cutoff
     */
    void deleteByStatusAndSentAtBefore(OutboxStatus status, LocalDateTime cutoff);
}
