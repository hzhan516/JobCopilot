package io.jobcopilot.resumeassistant.application.conversation;

import io.jobcopilot.resumeassistant.domain.config.service.DynamicConfigReader;
import io.jobcopilot.resumeassistant.api.conversation.dto.ConversationResponse;
import io.jobcopilot.resumeassistant.api.conversation.dto.ConversationSummaryResponse;
import io.jobcopilot.resumeassistant.api.conversation.dto.CreateConversationRequest;
import io.jobcopilot.resumeassistant.api.conversation.dto.SendMessageRequest;
import io.jobcopilot.resumeassistant.application.conversation.service.ConversationApplicationService;
import io.jobcopilot.resumeassistant.application.conversation.service.ConversationFailureMessageResolver;
import io.jobcopilot.resumeassistant.application.conversation.service.ConversationQueryService;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import io.jobcopilot.resumeassistant.domain.conversation.query.ConversationDetail;
import io.jobcopilot.resumeassistant.domain.conversation.query.ConversationSummary;
import io.jobcopilot.resumeassistant.domain.conversation.valueobject.AiReplyState;
import io.jobcopilot.resumeassistant.domain.conversation.valueobject.ConversationStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 对话门面实现单元测试
 * Conversation facade implementation unit tests
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Conversation Facade Implementation Tests")
class ConversationFacadeImplTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final String CONVERSATION_ID = UUID.randomUUID().toString();

    @Mock
    private ConversationApplicationService applicationService;

    @Mock
    private ConversationQueryService queryService;

    @Mock
    private ConversationFailureMessageResolver failureMessageResolver;

    @Mock
    private DynamicConfigReader configReader;

    @InjectMocks
    private ConversationFacadeImpl conversationFacade;

    @Test
    @DisplayName("Should create conversation")
    void shouldCreateConversation() {
        // 给定
        // Given
        CreateConversationRequest request = new CreateConversationRequest("New Chat", null, null);
        Conversation conv = Conversation.create(USER_ID, "New Chat", null, null);
        when(applicationService.createConversation(any())).thenReturn(conv);

        // 当
        // When
        ConversationResponse response = conversationFacade.createConversation(request, USER_ID);

        // 那么
        // Then
        assertThat(response.title()).isEqualTo("New Chat");
    }

    @Test
    @DisplayName("Should send message and return conversation response")
    void shouldSendMessageAndReturnResponse() {
        // 给定
        // Given
        SendMessageRequest request = new SendMessageRequest("Hello", null);
        Conversation conv = Conversation.create(USER_ID, "Chat", null, null);
        when(applicationService.sendMessage(any())).thenReturn(conv);

        // 当
        // When
        ConversationResponse response = conversationFacade.sendMessage(CONVERSATION_ID, request, USER_ID);

        // 那么
        // Then
        assertThat(response.title()).isEqualTo("Chat");
    }

    @Test
    @DisplayName("Should get conversation")
    void shouldGetConversation() {
        // 给定
        // Given
        Conversation conv = Conversation.create(USER_ID, "Chat", null, null);
        ConversationDetail detail = new ConversationDetail(
                conv.getId(), conv.getUserId(), conv.getTitle(), conv.getStatus(),
                conv.getResumeVersionId(), conv.getJobId(), conv.getCreatedAt(), conv.getUpdatedAt(),
                conv.getContextTokens(), conv.getCompactionRequestId(), conv.getAiReplyState(), conv.getMessages());
        when(queryService.getConversationDetail(any())).thenReturn(detail);

        // 当
        // When
        ConversationResponse response = conversationFacade.getConversation(CONVERSATION_ID, USER_ID, null, null);

        // 那么
        // Then
        assertThat(response.title()).isEqualTo("Chat");
    }

    @Test
    @DisplayName("Should list conversations")
    void shouldListConversations() {
        // 给定
        // Given
        List<ConversationSummary> conversations = List.of(
                new ConversationSummary(UUID.randomUUID(), USER_ID, "Chat 1", ConversationStatus.ACTIVE,
                        null, null, java.time.LocalDateTime.now(), java.time.LocalDateTime.now(),
                        AiReplyState.idle(), "Preview")
        );
        when(queryService.listConversations(any())).thenReturn(conversations);

        // 当
        // When
        List<ConversationSummaryResponse> result = conversationFacade.listConversations(USER_ID);

        // 那么
        // Then
        assertThat(result).hasSize(1);
    }

    @Test
    @DisplayName("Should resolve localized AI failure message")
    void shouldResolveLocalizedAiFailureMessage() {
        // 缁欏畾
        // Given
        when(failureMessageResolver.resolve("RATE_LIMITED", "zh-CN"))
                .thenReturn("AI 请求暂时过于频繁，请几分钟后再试。");

        // 褰?
        // When
        String message = conversationFacade.resolveAiFailureMessage("RATE_LIMITED", "zh-CN");

        // 閭ｄ箞
        // Then
        assertThat(message).isEqualTo("AI 请求暂时过于频繁，请几分钟后再试。");
    }
    @Test
    @DisplayName("Compaction advice follows the configured threshold and window")
    void compactionAdviceFollowsConfiguration() {
        Conversation conv = Conversation.create(USER_ID, "Chat", null, null);
        conv.recordTokenUsage(600, 0);
        when(applicationService.createConversation(any())).thenReturn(conv);
        when(configReader.get("chat.contextWindow")).thenReturn(Optional.of("1000"));
        when(configReader.get("chat.compactThreshold")).thenReturn(Optional.of("80"), Optional.of("50"));
        CreateConversationRequest request = new CreateConversationRequest("Chat", null, null);

        assertThat(conversationFacade.createConversation(request, USER_ID).compactAdvised()).isFalse();
        assertThat(conversationFacade.createConversation(request, USER_ID).compactAdvised()).isTrue();
    }

}
