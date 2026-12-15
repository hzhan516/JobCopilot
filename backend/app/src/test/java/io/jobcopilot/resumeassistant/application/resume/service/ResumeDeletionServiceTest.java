package io.jobcopilot.resumeassistant.application.resume.service;

import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeGroup;
import io.jobcopilot.resumeassistant.domain.resume.entity.ResumeVersion;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeGroupRepository;
import io.jobcopilot.resumeassistant.domain.resume.repository.ResumeVersionRepository;
import io.jobcopilot.resumeassistant.domain.resume.valueobject.ParseStatus;
import io.jobcopilot.resumeassistant.domain.shared.repository.StoredFileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * ResumeDeletionService 单元测试
 * 简历删除服务单元测试
 * <p>
 * 测试物理与逻辑删除完整路径：
 * Tests the full physical and logical deletion path:
 * - 删除组及所有版本
 * - Delete group and all versions
 * - 删除单个版本
 * - Delete single version
 * - 文件删除延后到事务提交之后
 * - File removal scheduled with the owner, performed after commit
 * - 空存储路径跳过
 * - Null storage path skip
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Resume Deletion Service Tests")
class ResumeDeletionServiceTest {

    @Mock
    private ResumeGroupRepository groupRepository;

    @Mock
    private ResumeVersionRepository versionRepository;

    @Mock
    private StoredFileRepository files;

    @InjectMocks
    private ResumeDeletionService service;

    private UUID groupId;
    private ResumeVersion originalVersion;
    private ResumeVersion convertedVersion;

    @BeforeEach
    void setUp() {
        groupId = UUID.randomUUID();
        UUID originalId = UUID.randomUUID();
        UUID convertedId = UUID.randomUUID();
        originalVersion = ResumeVersion.reconstruct(
                originalId, groupId, ResumeVersion.VersionType.ORIGINAL,
                "resume.pdf", "stored-resume.pdf", "application/pdf", 1024L,
                "storage/resume.pdf", null, null, null, ParseStatus.COMPLETED, null,
                ResumeVersion.Status.ACTIVE, java.time.LocalDateTime.now(), java.time.LocalDateTime.now()
        );
        convertedVersion = ResumeVersion.reconstruct(
                convertedId, groupId, ResumeVersion.VersionType.CONVERTED,
                null, null, "text/markdown", 0L,
                null, null, null, null, ParseStatus.PENDING, null,
                ResumeVersion.Status.ACTIVE, java.time.LocalDateTime.now(), java.time.LocalDateTime.now()
        );
    }

    // ==================== 删除组 ====================

    @Test
    @DisplayName("Should delete the group and schedule its files under the owner")
    void shouldDeleteGroupAndScheduleFiles() {
        UUID owner = givenGroupOwner();
        when(versionRepository.findAllByGroupId(groupId))
                .thenReturn(List.of(originalVersion, convertedVersion));

        service.deleteGroup(groupId);

        verify(files).markForDeletion("storage/resume.pdf", owner);
        verifyNoMoreInteractions(files);
        verify(versionRepository).deleteAllByGroupId(groupId);
        verify(groupRepository).delete(groupId);
    }

    // ==================== 删除版本 ====================

    @Test
    @DisplayName("Should delete the version and schedule its file")
    void shouldDeleteVersionAndScheduleItsFile() {
        UUID owner = givenGroupOwner();

        service.deleteVersion(originalVersion);

        verify(files).markForDeletion("storage/resume.pdf", owner);
        verify(versionRepository).delete(originalVersion.getId());
    }

    @Test
    @DisplayName("Should delete converted version without storage")
    void shouldDeleteConvertedVersionWithoutStorage() {
        givenGroupOwner();

        service.deleteVersion(convertedVersion);

        verify(files, never()).markForDeletion(anyString(), any());
        verify(versionRepository).delete(convertedVersion.getId());
    }

    // ==================== 边界条件 ====================

    @Test
    @DisplayName("Should delete group with no versions")
    void shouldDeleteGroupWithNoVersions() {
        when(versionRepository.findAllByGroupId(groupId)).thenReturn(List.of());

        service.deleteGroup(groupId);

        verifyNoInteractions(files);
        verify(versionRepository).deleteAllByGroupId(groupId);
        verify(groupRepository).delete(groupId);
    }

    private UUID givenGroupOwner() {
        UUID owner = UUID.randomUUID();
        ResumeGroup group = ResumeGroup.create(owner, "cv");
        when(groupRepository.findById(groupId)).thenReturn(java.util.Optional.of(group));
        return owner;
    }
}
