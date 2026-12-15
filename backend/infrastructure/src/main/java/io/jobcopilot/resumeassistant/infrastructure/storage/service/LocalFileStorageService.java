package io.jobcopilot.resumeassistant.infrastructure.storage.service;

import io.jobcopilot.resumeassistant.domain.shared.exception.StorageException;
import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.infrastructure.storage.config.StorageProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * File storage implementation using the local filesystem.
 * Activated when storage.type=local, suitable for single-node deployments or development environments.
 * 基于本地文件系统的存储实现，在 storage.type=local 时激活，适用于单节点部署或开发环境
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "storage", name = "type", havingValue = "local")
public class LocalFileStorageService implements FileStorageService {

    private static final int DATE_DEPTH = 3;
    private static final Pattern DATE_DIRECTORY = Pattern.compile("\\d{4}/\\d{2}/\\d{2}");

    private final StorageProperties storageProperties;

    private Path basePath;

    @PostConstruct
    public void init() {
        StorageProperties.Local local = storageProperties.getLocal();
        this.basePath = Paths.get(local.getBasePath(), local.getResumePath()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(basePath);
            log.info("Initialized local file storage at: {}", basePath);
        } catch (IOException e) {
            log.error("Failed to create local storage directory: {}", basePath, e);
            throw new StorageException("storage.init.failed", e);
        }
    }

    @Override
    public void upload(String objectKey, InputStream inputStream, long size, String contentType) {
        if (inputStream == null) {
            throw new StorageException("storage.upload.failed", new IllegalArgumentException("inputStream cannot be null"));
        }
        try {
            Path targetPath = withinBase(basePath, objectKey);
            Files.createDirectories(targetPath.getParent());
            Files.copy(inputStream, targetPath, StandardCopyOption.REPLACE_EXISTING);
            log.info("File uploaded to local storage: {}", targetPath);
        } catch (IOException e) {
            log.error("Failed to upload file to local storage: {}", objectKey, e);
            throw new StorageException("storage.upload.failed", e);
        }
    }

    @Override
    public Optional<InputStream> download(String objectKey) {
        try {
            Path filePath = resolvePath(objectKey);
            if (!Files.exists(filePath) || Files.isDirectory(filePath)) {
                return Optional.empty();
            }
            return Optional.of(Files.newInputStream(filePath));
        } catch (IOException e) {
            log.error("Failed to download file from local storage: {}", objectKey, e);
            throw new StorageException("storage.download.failed", e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            Path filePath = resolvePath(objectKey);
            boolean deleted = Files.deleteIfExists(filePath);
            if (deleted) {
                log.info("File deleted from local storage: {}", filePath);
            } else {
                log.warn("File not found in local storage: {}", objectKey);
            }
        } catch (IOException e) {
            log.error("Failed to delete file from local storage: {}", objectKey, e);
            throw new StorageException("storage.delete.failed", e);
        }
    }

    @Override
    public boolean exists(String objectKey) {
        Path filePath = resolvePath(objectKey);
        if (Files.notExists(filePath)) {
            return false;
        }
        if (!Files.exists(filePath)) {
            // Neither present nor provably absent, for example without permission to look.
            throw new StorageException("storage.check.failed", new IOException("Cannot inspect a stored file"));
        }
        return Files.isRegularFile(filePath);
    }

    @Override
    public String generatePresignedUrl(String objectKey, Duration expiration) {
        // Local storage cannot generate real presigned URLs; return a time-limited proxy URL instead.
        // In production behind a CDN or nginx, configure urlPrefix to emit valid external links.
        // 本地存储无法生成真正的预签名 URL，返回带过期时间的代理地址；生产环境配置 urlPrefix 可发出有效外链
        StorageProperties.Local local = storageProperties.getLocal();
        String urlPrefix = local.getUrlPrefix();

        if (urlPrefix == null || urlPrefix.isEmpty()) {
            Instant expiryTime = Instant.now().plus(expiration);
            return String.format("/api/storage/download?key=%s&expiry=%s", objectKey, expiryTime.toEpochMilli());
        }

        Instant expiryTime = Instant.now().plus(expiration);
        return String.format("%s/%s?expiry=%s", urlPrefix, objectKey, expiryTime.toEpochMilli());
    }

    /** The key is the complete, stable location; only files of earlier releases need to be searched for. */
    private Path resolvePath(String objectKey) {
        Path current = withinBase(basePath, objectKey);
        if (Files.exists(current) || !storageProperties.getLocal().isDateSubdirectory()) {
            return current;
        }
        List<Path> dated = datedDirectories().stream()
                .map(directory -> withinBase(directory, objectKey))
                .filter(Files::exists)
                .toList();
        if (dated.size() > 1) {
            throw new StorageException("storage.invalid.path",
                    new IllegalStateException("Several dated files match one key"));
        }
        return dated.isEmpty() ? current : dated.getFirst();
    }

    private Path withinBase(Path directory, String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new StorageException("storage.invalid.path",
                    new IllegalArgumentException("objectKey cannot be null or blank"));
        }
        Path resolved = directory.resolve(objectKey.replaceAll("[:*?\"<>|]", "_")).normalize();
        if (!resolved.startsWith(basePath) || resolved.equals(basePath)) {
            throw new StorageException("storage.invalid.path",
                    new IllegalArgumentException("Resolved path escapes base directory: " + objectKey));
        }
        return resolved;
    }

    /** The yyyy/MM/dd directories earlier releases wrote into. */
    private List<Path> datedDirectories() {
        try (Stream<Path> paths = Files.find(basePath, DATE_DEPTH, (path, attributes) -> attributes.isDirectory()
                && DATE_DIRECTORY.matcher(basePath.relativize(path).toString().replace('\\', '/')).matches())) {
            return paths.toList();
        } catch (IOException e) {
            throw new StorageException("storage.check.failed", e);
        }
    }

    @Override
    public List<String> list(String prefix) {
        List<Path> roots = new ArrayList<>();
        roots.add(basePath);
        if (storageProperties.getLocal().isDateSubdirectory()) {
            roots.addAll(datedDirectories());
        }
        return roots.stream().flatMap(root -> filesBelow(root, prefix)).distinct().toList();
    }

    private Stream<String> filesBelow(Path root, String prefix) {
        Path directory = withinBase(root, prefix);
        if (Files.notExists(directory)) {
            return Stream.empty();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile)
                    .map(path -> root.relativize(path).toString().replace('\\', '/'))
                    .toList()
                    .stream();
        } catch (IOException e) {
            throw new StorageException("storage.check.failed", e);
        }
    }

    public Path getAbsolutePath(String objectKey) {
        return resolvePath(objectKey);
    }
}
