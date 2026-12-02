package com.platform.application.runtime;

import com.platform.application.config.PlatformProperties;
import com.platform.application.config.RuntimeProperties;
import com.platform.persistence.jpa.entity.RuntimeFileEntity;
import com.platform.persistence.jpa.repository.RuntimeFileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * V4 attachment uploads on local disk ({@code platform.runtime.files.dir}, the {@code runtime-uploads}
 * compose volume): {@code POST /v4/interact/upload} stores into {@code sessions/<sessionId>/<id>-<name>},
 * {@code GET /v4/files/<token>/<name>} serves it without auth (like Voiceflow's CDN URLs, so models
 * and human agents can fetch it). The token is 32 random bytes in base62 (256-bit, unguessable).
 * Files expire when their session ends or after {@code platform.runtime.files.ttl}; the sweeper
 * deletes them.
 */
@Service
public class RuntimeFileService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeFileService.class);
    static final String FILES_PATH = "/v4/files/";

    /** A stored file's bytes + metadata, for serving or for a file action. */
    public record StoredFile(RuntimeFileEntity entity, byte[] bytes) {
    }

    /** Serving decision for {@code GET /v4/files/...}. */
    public record ServedFile(Path path, String contentType, String filename, long size, boolean inline) {
    }

    private final RuntimeFileRepository files;
    private final Path root;
    private final long maxBytes;
    private final Duration ttl;
    private final String publicBaseUrl;

    public RuntimeFileService(
            RuntimeFileRepository files,
            RuntimeProperties runtimeProperties,
            PlatformProperties platformProperties) {
        RuntimeProperties.Files config = runtimeProperties.files();
        this.files = files;
        this.root = Path.of(config.dir()).toAbsolutePath().normalize();
        this.maxBytes = config.maxBytes();
        this.ttl = config.ttl();
        this.publicBaseUrl = platformProperties.publicBaseUrlWithoutTrailingSlash();
    }

    public long maxBytes() {
        return maxBytes;
    }

    /**
     * Validates (non-empty, size cap, MIME allowlist, sniffed real type agrees with the declared
     * one) and stores an upload. The stored type is the sniffed binary type for images/PDF, else
     * the declared (or extension-derived) text type.
     */
    public RuntimeFileRef upload(RuntimeSessionPrincipal session, String originalFilename, String declaredType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw RuntimeApiException.badRequest("file", "file is required and must not be empty.");
        }
        if (bytes.length > maxBytes) {
            throw new RuntimeApiException(413, "file_too_large", "File exceeds the " + maxBytes + " byte limit.", "file");
        }
        String filename = RuntimeFileTypes.sanitizeFilename(originalFilename);
        String declared = RuntimeFileTypes.baseType(declaredType);
        if (declared == null || "application/octet-stream".equals(declared)) {
            declared = typeFromExtension(filename);
        }
        String sniffed = RuntimeFileTypes.sniff(bytes);
        String mimeType;
        if (sniffed != null && !"text".equals(sniffed)) {
            mimeType = sniffed;
            if (declared != null && !declared.equals(sniffed)) {
                throw RuntimeApiException.badRequest("file",
                        "The file content is " + sniffed + " but was declared as " + declared + ".");
            }
        } else if ("text".equals(sniffed) && declared != null && RuntimeFileTypes.isTextLike(declared)) {
            mimeType = declared;
        } else {
            throw RuntimeApiException.badRequest("file", "Unsupported or unrecognized file type"
                    + (declared == null ? "" : " (" + declared + ")") + ". Allowed: " + RuntimeFileTypes.UPLOAD_ALLOWLIST + ".");
        }
        if (!RuntimeFileTypes.UPLOAD_ALLOWLIST.contains(mimeType)) {
            throw RuntimeApiException.badRequest("file", "Unsupported file type " + mimeType
                    + ". Allowed: " + RuntimeFileTypes.UPLOAD_ALLOWLIST + ".");
        }

        UUID fileId = UUID.randomUUID();
        String storageKey = "sessions/" + session.sessionId() + "/" + fileId + "-" + filename;
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root)) {
            throw RuntimeApiException.badRequest("file", "Invalid file name.");
        }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to store uploaded file", e);
        }
        String token = RuntimeSessionKeys.randomBase62(32, 43);
        Instant now = Instant.now();
        files.save(RuntimeFileEntity.builder()
                .id(null)
                .sessionId(session.sessionId())
                .projectId(session.projectId())
                .token(token)
                .storageKey(storageKey)
                .filename(filename)
                .mimeType(mimeType)
                .sizeBytes(bytes.length)
                .createdAt(now)
                .expiresAt(now.plus(ttl))
                .build());
        return new RuntimeFileRef(publicUrl(token, filename), mimeType, filename, (long) bytes.length, storageKey);
    }

    String publicUrl(String token, String filename) {
        return publicBaseUrl + FILES_PATH + token + "/" + URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** The {@code /v4/files/<token>/...} token of {@code url} if it has that path shape, else empty. */
    static Optional<String> tokenOf(String url) {
        try {
            String path = URI.create(url.trim()).getRawPath();
            if (path == null || !path.startsWith(FILES_PATH)) {
                return Optional.empty();
            }
            String rest = path.substring(FILES_PATH.length());
            int slash = rest.indexOf('/');
            String token = slash >= 0 ? rest.substring(0, slash) : rest;
            return token.isBlank() ? Optional.empty() : Optional.of(token);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Whether {@code url} points at this platform's own public origin. */
    boolean isOwnOrigin(String url) {
        try {
            URI candidate = URI.create(url.trim());
            URI own = URI.create(publicBaseUrl);
            return candidate.getHost() != null && candidate.getHost().equalsIgnoreCase(own.getHost())
                    && candidate.getPort() == own.getPort();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A live (not expired) upload by token, read from local disk. */
    public Optional<StoredFile> load(String token) {
        return files.findByToken(token)
                .filter(f -> f.getExpiresAt().isAfter(Instant.now()))
                .flatMap(f -> {
                    Path path = resolve(f.getStorageKey());
                    if (path == null || !Files.isRegularFile(path)) {
                        return Optional.empty();
                    }
                    try {
                        return Optional.of(new StoredFile(f, Files.readAllBytes(path)));
                    } catch (IOException e) {
                        log.warn("Could not read runtime upload {}", f.getId());
                        return Optional.empty();
                    }
                });
    }

    /** What {@code GET /v4/files/{token}/{filename}} serves; empty → 404. */
    public Optional<ServedFile> serve(String token) {
        return files.findByToken(token)
                .filter(f -> f.getExpiresAt().isAfter(Instant.now()))
                .flatMap(f -> {
                    Path path = resolve(f.getStorageKey());
                    if (path == null || !Files.isRegularFile(path)) {
                        return Optional.empty();
                    }
                    String base = RuntimeFileTypes.baseType(f.getMimeType());
                    boolean active = RuntimeFileTypes.isActiveContent(base);
                    String contentType = active ? "application/octet-stream"
                            : RuntimeFileTypes.isTextLike(base) && base.startsWith("text/") ? base + "; charset=utf-8" : base;
                    boolean inline = !active && (RuntimeFileTypes.IMAGE_TYPES.contains(base) || RuntimeFileTypes.PDF.equals(base));
                    return Optional.of(new ServedFile(path, contentType, f.getFilename(), f.getSizeBytes(), inline));
                });
    }

    /** Deletes expired uploads (disk + row). @return how many rows were removed. */
    public int deleteExpired() {
        List<RuntimeFileEntity> expired = files.findTop200ByExpiresAtLessThanEqual(Instant.now());
        int removed = 0;
        for (RuntimeFileEntity f : expired) {
            Path path = resolve(f.getStorageKey());
            try {
                if (path != null) {
                    Files.deleteIfExists(path);
                    Path parent = path.getParent();
                    if (parent != null && parent.startsWith(root) && !parent.equals(root)) {
                        try (var listing = Files.list(parent)) {
                            if (listing.findAny().isEmpty()) {
                                Files.deleteIfExists(parent);
                            }
                        }
                    }
                }
            } catch (IOException e) {
                log.warn("Could not delete expired runtime upload {}", f.getId());
            }
            files.deleteById(f.getId());
            removed++;
        }
        return removed;
    }

    private Path resolve(String storageKey) {
        Path path = root.resolve(storageKey).normalize();
        return path.startsWith(root) ? path : null;
    }

    static String typeFromExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".pdf")) return RuntimeFileTypes.PDF;
        if (lower.endsWith(".csv")) return "text/csv";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "text/markdown";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".txt") || lower.endsWith(".log")) return "text/plain";
        return null;
    }
}
