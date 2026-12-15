package io.jobcopilot.resumeassistant.application.conversation.service;

import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.api.conversation.port.ConversationStreamPort;
import io.jobcopilot.resumeassistant.application.conversation.command.SendMessageCommand;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Message;
import io.jobcopilot.resumeassistant.domain.conversation.exception.ConversationException;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.conversation.valueobject.MessageRole;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.List;

/**
 * Handles message-related operations within a conversation: sending user messages,
 * persisting AI replies, and managing the AI stream lifecycle.
 * 处理对话内的消息相关操作：发送用户消息、持久化 AI 回复、管理 AI 流生命周期。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMessageService {

    private final ConversationRepository conversationRepository;
    private final ConversationLifecycleService lifecycleService;
    private final ConversationContextService contextService;
    private final ConversationAttachmentService attachmentService;
    private final AiOptimizedResumeService aiOptimizedResumeService;
    private final ConversationStreamPort streamPort;
    private final OperationalErrorRepository errorRepository;

    @Transactional(timeout = 30)
    public Conversation sendMessage(SendMessageCommand command) {
        log.info("Sending message to conversation: {}", command.conversationId());
        Conversation conversation = lifecycleService.getConversationWithOwnershipCheck(
                command.conversationId(), command.userId());

        List<String> attachmentUrls = attachmentService.validateReferences(
                command.conversationId(), command.userId(), command.fileUrls());
        String primaryAttachment = attachmentUrls.isEmpty() ? null : attachmentUrls.getFirst();
        conversation.addMessage(command.role(), command.content(), primaryAttachment);
        conversation.autoGenerateTitle(command.content());
        int userMessageSequence = conversation.getMessages().get(conversation.getMessages().size() - 1).getSequence();
        UUID requestId = UUID.randomUUID();
        conversation.requestAiReply(requestId, userMessageSequence);
        Conversation saved = conversationRepository.save(conversation);

        boolean isInit = saved.getMessages().stream()
                .noneMatch(m -> m.getRole() == MessageRole.ASSISTANT);
        contextService.queueConversationRequest(saved, command.content(), isInit, requestId,
                userMessageSequence, attachmentUrls);

        return saved;
    }

    @Transactional(timeout = 30)
    public boolean saveAiReply(UUID conversationId, UUID requestId, String content, String fileUrl,
                               String aiOptimizedMarkdown, int promptTokens, int completionTokens) {
        log.info("Saving AI reply for conversation: {}", conversationId);
        Conversation conversation = findForAiResult(conversationId).orElse(null);
        if (conversation == null) {
            return false;
        }

        if (!conversation.getAiReplyState().isPending()
                || !conversation.getAiReplyState().matches(requestId)) {
            log.info("Ignoring duplicate or stale AI reply: conversation={}, requestId={}, currentRequestId={}, status={}",
                    conversationId, requestId, conversation.getAiReplyState().requestId(),
                    conversation.getAiReplyState().status());
            return false;
        }

        String finalContent = content;
        if (aiOptimizedMarkdown != null && !aiOptimizedMarkdown.isBlank()
                && conversation.getResumeVersionId() != null) {
            UUID aiVersionId = aiOptimizedResumeService.saveOrUpdateAiOptimizedResume(conversation, aiOptimizedMarkdown);
            finalContent = content + "\n\n---\n\n" + aiOptimizedMarkdown;
            contextService.deferVectorGeneration(aiVersionId, aiOptimizedMarkdown);
        }

        if (!conversation.completeAiReply(requestId, finalContent, fileUrl, promptTokens, completionTokens)) {
            return false;
        }
        conversationRepository.save(conversation);

        log.info("AI reply saved for conversation: {}, promptTokens={}, completionTokens={}",
                conversationId, promptTokens, completionTokens);
        return true;
    }

    @Transactional(timeout = 30)
    public boolean failAiReply(UUID conversationId, UUID requestId, String errorCode) {
        Conversation conversation = findForAiResult(conversationId).orElse(null);
        if (conversation == null) {
            return false;
        }
        if (!conversation.failAiReply(requestId, errorCode)) {
            log.info("Ignoring duplicate or stale failed reply: conversation={}, requestId={}",
                    conversationId, requestId);
            return false;
        }
        conversationRepository.save(conversation);
        errorRepository.recordOnce(OperationalError.of(OperationalError.Source.AI_REPLY, errorCode,
                conversationId.toString(), requestId.toString(), "AI reply failed", LocalDateTime.now()));
        return true;
    }

    @Transactional(timeout = 30)
    public Conversation retryAiReply(UUID conversationId, UUID userId) {
        Conversation conversation = lifecycleService.getConversationWithOwnershipCheck(conversationId, userId);
        Integer userSequence = conversation.getAiReplyState().userMessageSequence();
        if (userSequence == null) {
            throw new ConversationException("conversation.ai.reply.retry.not.allowed");
        }
        Message originalMessage = conversation.getMessages().stream()
                .filter(message -> message.getSequence() == userSequence && message.getRole() == MessageRole.USER)
                .findFirst()
                .orElseThrow(() -> new ConversationException("conversation.ai.reply.retry.not.allowed"));
        UUID requestId = UUID.randomUUID();
        conversation.retryAiReply(requestId);
        Conversation saved = conversationRepository.save(conversation);
        List<String> attachmentUrls = originalMessage.getFileUrl() == null
                ? List.of() : List.of(originalMessage.getFileUrl());
        contextService.queueConversationRequest(saved, originalMessage.getContent(), false,
                requestId, userSequence, attachmentUrls);
        return saved;
    }

    public void completeAiReply(UUID conversationId, String content) {
        streamPort.completeReply(conversationId.toString(), content);
        log.info("Completed AI stream reply for conversation: {}", conversationId);
    }

    public void failAiReply(UUID conversationId, String errorMessage) {
        streamPort.failReply(conversationId.toString(), errorMessage);
        log.warn("Failed AI stream reply for conversation: {}, error: {}", conversationId, errorMessage);
    }

    // A result can outlive its conversation; throwing would dead-letter it and keep the reply text.
    private Optional<Conversation> findForAiResult(UUID conversationId) {
        Optional<Conversation> conversation = conversationRepository.findById(conversationId);
        if (conversation.isEmpty()) {
            log.info("Discarding AI result for a deleted conversation: {}", conversationId);
        }
        return conversation;
    }
}
