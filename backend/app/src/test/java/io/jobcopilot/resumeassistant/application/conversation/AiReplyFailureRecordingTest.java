package io.jobcopilot.resumeassistant.application.conversation;

import io.jobcopilot.resumeassistant.domain.user.repository.AccountPurgeRepository;
import io.jobcopilot.resumeassistant.application.conversation.scheduler.AiReplyTimeoutScheduler;
import io.jobcopilot.resumeassistant.application.conversation.service.ConversationMessageService;
import io.jobcopilot.resumeassistant.domain.admin.entity.OperationalError;
import io.jobcopilot.resumeassistant.domain.admin.repository.OperationalErrorRepository;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.conversation.valueobject.MessageRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AI Reply Failure Recording Tests")
class AiReplyFailureRecordingTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private OperationalErrorRepository errorRepository;
    @Mock
    private AccountPurgeRepository purges;
    @InjectMocks
    private ConversationMessageService messageService;
    @InjectMocks
    private AiReplyTimeoutScheduler timeoutScheduler;

    private final UUID requestId = UUID.randomUUID();

    private Conversation pendingConversation() {
        Conversation conversation = Conversation.create(UUID.randomUUID(), "Chat", null, null);
        conversation.addMessage(MessageRole.USER, "hi", null);
        conversation.requestAiReply(requestId, 1);
        return conversation;
    }

    @Test
    @DisplayName("A matching failure is recorded; a re-delivery is not")
    void recordsMatchingFailureOnce() {
        Conversation conversation = pendingConversation();
        when(conversationRepository.findById(conversation.getId())).thenReturn(Optional.of(conversation));

        messageService.failAiReply(conversation.getId(), requestId, "LLM_UNAVAILABLE");
        messageService.failAiReply(conversation.getId(), requestId, "LLM_UNAVAILABLE");

        OperationalError error = recorded();
        assertThat(error.source()).isEqualTo(OperationalError.Source.AI_REPLY);
        assertThat(error.attemptId()).isEqualTo(requestId.toString());
        assertThat(error.errorCode()).isEqualTo("LLM_UNAVAILABLE");
    }

    @Test
    @DisplayName("A timed out reply is recorded")
    void recordsTimeout() {
        when(conversationRepository.findPendingAiRepliesStartedBefore(any()))
                .thenReturn(List.of(pendingConversation()));

        timeoutScheduler.timeoutExpiredReplies();

        assertThat(recorded().errorCode()).isEqualTo("END_TO_END_TIMEOUT");
    }

    private OperationalError recorded() {
        ArgumentCaptor<OperationalError> error = ArgumentCaptor.forClass(OperationalError.class);
        verify(errorRepository).recordOnce(error.capture());
        return error.getValue();
    }
}
