package io.jobcopilot.resumeassistant.application.conversation.service;

import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/**
 * An AI result can arrive after its conversation was deleted. Throwing would retry it and then keep
 * the reply text in the dead letter queue, so it has to be reported as stale instead.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Late AI results for deleted conversations")
class LateAiResultForDeletedConversationTest {

    @Mock
    private ConversationRepository conversationRepository;

    @InjectMocks
    private ConversationMessageService messageService;

    @InjectMocks
    private ConversationCompactionService compactionService;

    private final UUID conversationId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    private void conversationIsGone() {
        when(conversationRepository.findById(conversationId)).thenReturn(Optional.empty());
    }

    private void assertNothingSaved() {
        verify(conversationRepository, never()).save(any());
    }

    @Test
    void discardsALateReply() {
        conversationIsGone();

        assertFalse(messageService.saveAiReply(conversationId, requestId, "late", null, null, 1, 1));
        assertNothingSaved();
    }

    @Test
    void discardsALateReplyFailure() {
        conversationIsGone();

        assertFalse(messageService.failAiReply(conversationId, requestId, "PROVIDER_ERROR"));
        assertNothingSaved();
    }

    @Test
    void discardsALateCompactionResult() {
        conversationIsGone();

        assertFalse(compactionService.applyCompactionResult(
                conversationId.toString(), requestId.toString(), "late summary", 2, 10));
        assertNothingSaved();
    }

    @Test
    void discardsALateCompactionFailure() {
        conversationIsGone();

        assertFalse(compactionService.failCompaction(conversationId.toString(), requestId.toString()));
        assertNothingSaved();
    }
}
