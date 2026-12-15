package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.conversation.port.ConversationStreamPort;
import io.jobcopilot.resumeassistant.domain.shared.port.BrokerPurgePort;
import io.jobcopilot.resumeassistant.domain.shared.port.FeedbackSamplePort;
import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Removes every controlled copy outside the database, then verifies it is gone. Each step can be repeated, so
 * an interrupted cleanup simply runs again. It never runs inside a database transaction.
 */
@Component
@RequiredArgsConstructor
class AccountDataCleaner {

    private final UserDataPurger purger;
    private final StoredFileRepository files;
    private final FileStorageService storage;
    private final BrokerPurgePort broker;
    private final FeedbackSamplePort feedback;
    private final ConversationStreamPort streams;

    void removeExternalCopies(UUID userId) {
        List<String> conversations = purger.conversationIds(userId);
        broker.removeMessagesNaming(purger.identifiers(userId));
        removeFiles(userId, conversations);
        feedback.removeSamples(userId);
        conversations.forEach(streams::discard);
    }

    private void removeFiles(UUID userId, List<String> conversations) {
        Set<String> keys = new LinkedHashSet<>(files.keysOf(userId));
        keys.addAll(purger.resumeFileKeys(userId));
        // Listing the user's own prefixes also finds unsent attachments and those of earlier releases.
        conversations.forEach(id -> keys.addAll(storage.list("conversations/" + id + "/")));
        boolean shared = false;
        for (String key : keys) {
            if (files.isUsedByAnotherUser(key, userId)) {
                shared = true;
                continue;
            }
            storage.delete(key);
            if (storage.exists(key)) {
                throw new IllegalStateException("A stored object survived its deletion");
            }
        }
        if (shared) {
            throw new PurgeBlockedException("FILE_SHARED_WITH_ANOTHER_ACCOUNT");
        }
    }
}
