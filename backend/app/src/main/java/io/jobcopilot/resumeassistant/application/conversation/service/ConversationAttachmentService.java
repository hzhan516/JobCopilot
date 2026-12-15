package io.jobcopilot.resumeassistant.application.conversation.service;

import io.jobcopilot.resumeassistant.application.user.TrackedFileStore;
import io.jobcopilot.resumeassistant.domain.conversation.entity.Conversation;
import io.jobcopilot.resumeassistant.domain.conversation.exception.ConversationException;
import io.jobcopilot.resumeassistant.domain.conversation.repository.ConversationRepository;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.shared.service.StorageReferencePolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Handles attachment uploads for conversations: security validation, storage, and presigned URL generation.
 * 处理对话附件上传：安全校验、存储和预签名 URL 生成。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationAttachmentService {

    private static final long MAX_ATTACHMENT_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "docx", "txt", "md");
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "text/plain",
            "text/markdown",
            "text/x-markdown",
            "application/octet-stream");

    private final ConversationRepository conversationRepository;
    private final ConversationLifecycleService lifecycleService;
    private final FileStorageService fileStorageService;
    private final TrackedFileStore fileStore;
    private final StorageReferencePolicy storageReferencePolicy;

    public String uploadAttachment(UUID conversationId, UUID userId, InputStream inputStream,
                                    long size, String contentType, String fileName) {
        log.info("Uploading attachment for conversation: {}", conversationId);
        lifecycleService.getConversationWithOwnershipCheck(conversationId, userId);

        if (size <= 0 || size > MAX_ATTACHMENT_BYTES) {
            throw new ConversationException("attachment.size.invalid");
        }
        if (fileName == null || fileName.isBlank()) {
            throw new ConversationException("attachment.filename.required");
        }
        String extension = extensionOf(fileName);
        if (!ALLOWED_EXTENSIONS.contains(extension)
                || contentType == null
                || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new ConversationException("attachment.type.invalid");
        }
        String safeFileName = fileName.replaceAll("[\\\\/]", "_")
                .replaceAll("\\.\\.+", "_")
                .replaceAll("[\\x00-\\x1f\\x7f]", "_");
        String objectKey = "conversations/" + conversationId + "/" + UUID.randomUUID() + "_" + safeFileName;
        fileStore.upload(objectKey, userId, inputStream, size, contentType);

        int expiryHours = storageReferencePolicy.presignedUrlExpirationHours();
        String fileUrl = fileStorageService.generatePresignedUrl(objectKey, Duration.ofHours(expiryHours));
        log.info("Attachment uploaded for conversation: {}, size={}, contentType={}",
                conversationId, size, contentType);
        return fileUrl;
    }

    public List<String> validateReferences(UUID conversationId, UUID userId, List<String> fileUrls) {
        if (fileUrls == null || fileUrls.isEmpty()) {
            return List.of();
        }
        lifecycleService.getConversationWithOwnershipCheck(conversationId, userId);
        if (fileUrls.size() > 3) {
            throw new ConversationException("attachment.count.invalid");
        }
        String marker = "conversations/" + conversationId + "/";
        return fileUrls.stream().map(String::trim).peek(url -> {
            String decoded;
            try {
                decoded = URLDecoder.decode(url, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                throw new ConversationException("attachment.reference.invalid");
            }
            if (url.length() > 2048 || !decoded.contains(marker) || !storageReferencePolicy.isManagedReference(url)) {
                throw new ConversationException("attachment.reference.invalid");
            }
        }).toList();
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
