package io.jobcopilot.resumeassistant.application.conversation.scheduler;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** Converts abandoned PENDING replies into an explicit terminal TIMED_OUT state. */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiReplyTimeoutScheduler {

    private final ConversationRepository conversationRepository;
    private final OperationalErrorRepository errorRepository;
    private final AccountPurgeRepository purges;

    @Value("${app.ai-chat.end-to-end-deadline-seconds:120}")
    private long deadlineSeconds;

    @Scheduled(fixedDelayString = "${app.ai-chat.watchdog-interval-ms:15000}")
    @SchedulerLock(name = "AiReplyTimeoutWatchdog", lockAtMostFor = "2m", lockAtLeastFor = "1s")
    @Transactional(timeout = 30)
    public void timeoutExpiredReplies() {
        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(deadlineSeconds);
        for (Conversation conversation : conversationRepository.findPendingAiRepliesStartedBefore(cutoff)) {
            // Writes to an account being purged are refused, which would roll back everybody else's timeouts.
            if (purges.find(conversation.getUserId()).isPresent()) {
                continue;
            }
            var requestId = conversation.getAiReplyState().requestId();
            if (requestId != null && conversation.timeoutAiReply(requestId)) {
                conversationRepository.save(conversation);
                errorRepository.recordOnce(OperationalError.of(OperationalError.Source.AI_REPLY,
                        conversation.getAiReplyState().errorCode(), conversation.getId().toString(),
                        requestId.toString(), "AI reply timed out", LocalDateTime.now()));
                log.warn("AI reply timed out: conversation={}, requestId={}",
                        conversation.getId(), requestId);
            }
        }
    }
}
