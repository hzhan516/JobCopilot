package io.jobcopilot.resumeassistant.application.resume.service;

import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeGroup;
import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeVersion;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeVersionRepository;
import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Handles physical and logical deletion of resume groups and versions.
 * 处理简历组和版本的物理及逻辑删除。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResumeDeletionService {

    private final ResumeGroupRepository groupRepository;
    private final ResumeVersionRepository versionRepository;
    private final StoredFileRepository files;

    @Transactional(timeout = 30)
    public void deleteGroup(UUID groupId) {
        List<ResumeVersion> versions = versionRepository.findAllByGroupId(groupId);
        groupRepository.findById(groupId).ifPresent(group -> versions.forEach(
                version -> scheduleFileDeletion(version, group.getUserId())));
        versionRepository.deleteAllByGroupId(groupId);
        groupRepository.delete(groupId);
        log.info("Resume group deleted: groupId={}", groupId);
    }

    @Transactional(timeout = 30)
    public void deleteVersion(ResumeVersion version) {
        groupRepository.findById(version.getGroupId())
                .ifPresent(group -> scheduleFileDeletion(version, group.getUserId()));
        versionRepository.delete(version.getId());
        log.info("Resume version deleted: versionId={}", version.getId());
    }

    // Removed by the background worker after this transaction commits, so a rollback keeps the file.
    private void scheduleFileDeletion(ResumeVersion version, UUID userId) {
        if (version.getStoragePath() != null) {
            files.markForDeletion(version.getStoragePath(), userId);
        }
    }
}
