package io.jobcopilot.resumeassistant.application.resume.service;

import io.jobcopilot.resumeassistant.application.resume.command.ResumeUploadCommand;
import io.jobcopilot.resumeassistant.application.user.TrackedFileStore;
import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeGroup;
import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeVersion;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeVersionRepository;
import io.jobcopilot.resumeassistant.domain.resume.service.ResumeConverterService;
import io.jobcopilot.resumeassistant.domain.resume.service.VectorGenerationService;
import io.jobcopilot.resumeassistant.domain.shared.event.ai.ResumeParseCommand;
import io.jobcopilot.resumeassistant.domain.shared.port.AiMessagePublisherPort;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.util.UUID;

/**
 * Handles the initial upload flow: storage, auto-conversion, vector generation,
 * and async parse command publication.
 * 处理初始上传流程：存储、自动转换、向量生成及异步解析命令发布。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResumeUploadHandler {

    private final ResumeGroupRepository groupRepository;
    private final ResumeVersionRepository versionRepository;
    private final FileStorageService fileStorageService;
    private final TrackedFileStore fileStore;
    private final ResumeConverterService resumeConverterService;
    private final VectorGenerationService vectorGenerationService;
    private final AiMessagePublisherPort aiMessagePublisherPort;
    private final TransactionOperations transaction;

    /** The file is stored and converted before the transaction opens, so no transaction spans that I/O. */
    public ResumeGroup upload(ResumeUploadCommand command, UUID userId) {
        ResumeGroup group = ResumeGroup.create(userId, command.title());

        String sanitizedFileName = command.fileName() != null
                ? command.fileName().replaceAll("[:*?\"<>|\\\\/]", "_")
                : "unnamed";
        String storagePath = UUID.randomUUID().toString() + "_" + sanitizedFileName;

        fileStore.upload(storagePath, userId, command.inputStream(),
                command.fileSize(), command.contentType());
        String markdown = convertOrDiscard(storagePath, command.contentType());
        return transaction.execute(status -> {
            // Only a confirmed rollback discards the file: after a lost commit the resume may well exist.
            fileStore.discardOnRollback(storagePath);
            return register(group, command, storagePath, markdown);
        });
    }

    private String convertOrDiscard(String storagePath, String contentType) {
        try {
            return resumeConverterService.convertToMarkdown(storagePath, contentType);
        } catch (RuntimeException e) {
            fileStore.discard(storagePath);
            throw e;
        }
    }

    private ResumeGroup register(ResumeGroup group, ResumeUploadCommand command, String storagePath,
                                 String markdown) {
        group.uploadOriginalVersion(command.fileName(), command.contentType(),
                command.fileSize(), storagePath);
        groupRepository.save(group);

        ResumeVersion converted = group.getActiveVersionByType(ResumeVersion.VersionType.CONVERTED);
        if (converted != null && markdown != null) {
            converted.editContent(markdown);
            versionRepository.save(converted);
            vectorGenerationService.generateForResume(converted.getId(), markdown);
            log.info("Auto-converted and vectored for groupId={}", group.getId());
        }

        ResumeVersion original = group.getVersions().stream()
                .filter(v -> v.getVersionType() == ResumeVersion.VersionType.ORIGINAL)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Original version not found after upload"));

        original.markParsing();
        versionRepository.save(original);

        String presignedUrl = fileStorageService.generatePresignedUrl(
                original.getStoragePath(), Duration.ofHours(1));
        ResumeParseCommand parseCommand = new ResumeParseCommand(
                original.getId().toString(), presignedUrl, command.contentType());

        // This port writes a transactional outbox row; RabbitMQ delivery is handled by OutboxRelayScheduler.
        // 该端口只写入事务性 outbox 行，真正的 RabbitMQ 投递由 OutboxRelayScheduler 完成。
        aiMessagePublisherPort.sendResumeForParsing(parseCommand);
        log.info("Triggered async resume parsing for versionId={}", original.getId());

        log.info("Resume uploaded: groupId={}, userId={}", group.getId(), group.getUserId());
        return group;
    }
}
