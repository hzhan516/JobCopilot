package io.jobcopilot.resumeassistant.infrastructure.storage.service;

import io.jobcopilot.resumeassistant.infrastructure.storage.config.StorageProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Managed storage reference policy")
class ConfiguredStorageReferencePolicyTest {

    private final StorageProperties properties = new StorageProperties();
    private final ConfiguredStorageReferencePolicy policy = new ConfiguredStorageReferencePolicy(properties);

    @Test
    @DisplayName("MinIO references must point at the configured endpoint host")
    void minioHostMustMatch() {
        properties.setType("minio");
        properties.getMinio().setEndpoint("http://minio:9000");

        assertThat(policy.isManagedReference("http://minio:9000/bucket/key")).isTrue();
        assertThat(policy.isManagedReference("http://evil.example.com/bucket/key")).isFalse();
        assertThat(policy.isManagedReference("ftp://minio:9000/key")).isFalse();
    }

    @Test
    @DisplayName("Local download links count only when local storage is configured")
    void localDownloadLinksDependOnType() {
        properties.setType("local");
        assertThat(policy.isManagedReference("/api/storage/download?key=a")).isTrue();

        properties.setType("minio");
        assertThat(policy.isManagedReference("/api/storage/download?key=a")).isFalse();
    }

    @Test
    @DisplayName("An unconfigured endpoint matches nothing")
    void blankEndpointMatchesNothing() {
        properties.setType("s3");
        properties.getS3().setEndpoint("");

        assertThat(policy.isManagedReference("https://anything.example.com/key")).isFalse();
    }

    @Test
    @DisplayName("The link lifetime comes from the configuration")
    void expirationComesFromConfiguration() {
        properties.setPresignedUrlExpirationHours(3);

        assertThat(policy.presignedUrlExpirationHours()).isEqualTo(3);
    }
}
