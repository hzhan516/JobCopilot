package io.jobcopilot.resumeassistant.infrastructure.storage.service;

import io.jobcopilot.resumeassistant.domain.shared.service.StorageReferencePolicy;
import io.jobcopilot.resumeassistant.infrastructure.storage.config.StorageProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Locale;

/** Decides from the storage configuration whether a file reference belongs to this deployment. */
@Component
@RequiredArgsConstructor
public class ConfiguredStorageReferencePolicy implements StorageReferencePolicy {

    private static final String LOCAL_DOWNLOAD_PREFIX = "/api/storage/download?";

    private final StorageProperties storageProperties;

    @Override
    public int presignedUrlExpirationHours() {
        return storageProperties.getPresignedUrlExpirationHours();
    }

    @Override
    public boolean isManagedReference(String reference) {
        if (reference.startsWith(LOCAL_DOWNLOAD_PREFIX)) {
            return "local".equalsIgnoreCase(storageProperties.getType());
        }
        try {
            URI uri = URI.create(reference);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                return false;
            }
            String expected = expectedEndpoint();
            if (expected == null || expected.isBlank()) {
                return false;
            }
            URI expectedUri = URI.create(expected.contains("://") ? expected : "https://" + expected);
            return uri.getHost() != null && uri.getHost().equalsIgnoreCase(expectedUri.getHost());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String expectedEndpoint() {
        return switch (storageProperties.getType().toLowerCase(Locale.ROOT)) {
            case "minio" -> storageProperties.getMinio().getEndpoint();
            case "s3" -> storageProperties.getS3().getEndpoint();
            case "oss" -> storageProperties.getOss().getCdnDomain().isBlank()
                    ? storageProperties.getOss().getEndpoint() : storageProperties.getOss().getCdnDomain();
            case "local" -> storageProperties.getLocal().getUrlPrefix();
            default -> "";
        };
    }
}
