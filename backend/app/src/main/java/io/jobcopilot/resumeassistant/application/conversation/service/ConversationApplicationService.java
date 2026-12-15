package io.jobcopilot.resumeassistant.application.conversation.service;

import org.springframework.transaction.annotation.Propagation;
import io.jobcopilot.resumeassistant.application.conversation.command.CreateConversationCommand;
import io.jobcopilot.resumeassistant.application.conversation.command.SendMessageCommand;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.util.UUID;

/**
 * Thin orchestrator that delegates to focused conversation sub-services.
 * Keeps the facade stable while the internal services evolve independently.
 * 薄层编排器，将操作委托给聚焦的对话子服务。保持 Facade 稳定，内部服务可独立演进。
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConversationApplicationService {

    private final ConversationLifecycleService lifecycleService;
    private final ConversationMessageService messageService;
    private final ConversationAttachmentService attachmentService;

    @Transactional(timeout = 30)
    public Conversation createConversation(CreateConversationCommand command) {
        return lifecycleService.createConversation(command);
    }

    @Transactional(timeout = 30)
    public Conversation sendMessage(SendMessageCommand command) {
        return messageService.sendMessage(command);
    }

    @Transactional(timeout = 30)
    public boolean saveAiReply(UUID conversationId, UUID requestId, String content, String fileUrl,
                               String aiOptimizedMarkdown, int promptTokens, int completionTokens) {
        return messageService.saveAiReply(conversationId, requestId, content, fileUrl,
                aiOptimizedMarkdown, promptTokens, completionTokens);
    }

    @Transactional(timeout = 30)
    public boolean failAiReply(UUID conversationId, UUID requestId, String errorCode) {
        return messageService.failAiReply(conversationId, requestId, errorCode);
    }

    @Transactional(timeout = 30)
    public Conversation retryAiReply(UUID conversationId, UUID userId) {
        return messageService.retryAiReply(conversationId, userId);
    }

    // Overrides the class's read-only transaction: nothing here may hold a connection across the file write.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String uploadAttachment(UUID conversationId, UUID userId, InputStream inputStream,
                                    long size, String contentType, String fileName) {
        return attachmentService.uploadAttachment(conversationId, userId, inputStream, size, contentType, fileName);
    }

    @Transactional(timeout = 30)
    public void closeConversation(UUID conversationId, UUID userId) {
        lifecycleService.closeConversation(conversationId, userId);
    }

    @Transactional(timeout = 30)
    public void deleteConversation(UUID conversationId, UUID userId) {
        lifecycleService.deleteConversation(conversationId, userId);
    }

    public void completeAiReply(UUID conversationId, String content) {
        messageService.completeAiReply(conversationId, content);
    }

    public void notifyAiReplyFailure(UUID conversationId, String errorMessage) {
        messageService.failAiReply(conversationId, errorMessage);
    }
}
