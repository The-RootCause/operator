package com.platform.application.knowledge;

import com.platform.application.config.KbUploadsProperties;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Local-disk storage for {@code UPLOADED_OBJECT}-kind knowledge base sources — this is a
 * self-hosted stack with no S3/object-store service in {@code infra/docker-compose.yml}, so
 * uploaded files are written straight to a dedicated directory on whatever disk the backend
 * process/container has ({@code kb.uploads.dir}, env var {@code KB_UPLOADS_DIR} — see
 * {@code application.yml}'s comment for the exact host-run-vs-container path convention, and
 * {@code infra/docker-compose.yml}'s new {@code kb-uploads-data} named volume, same pattern as
 * {@code pgdata}/{@code gitea-data}) rather than a real object-storage backend. A deliberate,
 * documented scope choice per the product task's own framing — not an oversight — and easy to swap
 * for a real object store later since every caller only ever sees this service's {@link
 * StoredFile} record, never a raw path construction of its own.
 *
 * <p>Layout: {@code <uploads.dir>/<kbId>/<random-uuid>-<sanitized-original-filename>}. The
 * knowledge base id namespaces files per-KB (mirrors {@code kb_vectors_<kbId>} pgvector table
 * naming over in {@code KnowledgeIngestionService}); the random-uuid prefix avoids same-named-file
 * collisions within one KB without needing a database lookup first. The sanitized original
 * filename is kept in the stored path (rather than discarded) purely so a source's persisted
 * {@code kb_sources.uri} stays human-legible when inspected directly — there is no separate
 * "original filename" column on {@code kb_sources} today, so the path itself is the only place
 * that information survives.
 *
 * <p><b>Content-addressed blobs</b> (docs/retrieval.md "Uploaded files"): every stored upload is
 * also kept as {@code <uploads.dir>/blobs/<projectId>/<sha256 of the bytes>}, and that sha256 is the
 * source's {@code kb_sources.checksum} (kb.yaml {@code sha256:}). git only ever carries an upload's
 * stored file name and that hash, never the bytes; when a fork, a gitless merge or a git sync lists
 * an upload whose file isn't in the target KB's directory, {@link #restoreFromBlob} puts it back
 * from the blob. Blobs are scoped per project (environments of one project share them; another
 * project can't pull a file in by naming its hash) and never deleted with a KB, so a merge after
 * the source KB was deleted still finds the bytes. An upload stored before blobs existed gets its
 * blob on its next reindex ({@code KnowledgeIngestionService}) or fork copy.
 */
@Service
public class KbUploadStorageService {

    private static final Logger log = LoggerFactory.getLogger(KbUploadStorageService.class);

    /**
     * 20MB — generous for a handbook chapter or a multi-page PDF, small enough to keep ingestion's
     * synchronous fetch/chunk/embed pass (see {@code KnowledgeIngestionService}'s own class
     * javadoc on why that pipeline isn't async yet) from tying up an HTTP request for too long.
     * Matches {@code application.yml}'s {@code spring.servlet.multipart.max-file-size}, which
     * rejects an oversized part even earlier, before Spring hands control to this service at all.
     */
    static final long MAX_UPLOAD_BYTES = 20L * 1024 * 1024;

    private final Path uploadsRoot;

    /** KB -> environment -> project, for the blob scope; without them (null, plain unit tests) there are no blobs. */
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final EnvironmentRepository environmentRepository;

    static final String BLOBS_DIR = "blobs";
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");

    public KbUploadStorageService(KbUploadsProperties properties,
                                  KnowledgeBaseRepository knowledgeBaseRepository,
                                  EnvironmentRepository environmentRepository) {
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.environmentRepository = environmentRepository;
        this.uploadsRoot = Path.of(properties.dir()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(uploadsRoot);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create knowledge base uploads directory: " + uploadsRoot, e);
        }
        log.info("Knowledge base uploads directory: {}", uploadsRoot);
    }

    /** {@code absolutePath} is what gets persisted verbatim as the created source's {@code kb_sources.uri}. */
    public record StoredFile(String absolutePath, String originalFilename, String extension, long sizeBytes, String sha256) {
    }

    /**
     * Validates (non-empty, within {@link #MAX_UPLOAD_BYTES}, an allowed extension per {@link
     * KbUploadedFileTypes}) and writes {@code file} to disk under this KB's own subdirectory.
     * Throws {@link IllegalArgumentException} for any validation failure (mapped to a 400 by
     * {@code GlobalExceptionHandler}, this codebase's established convention) and {@link
     * IllegalStateException} for a genuine disk I/O failure.
     */
    public StoredFile store(UUID kbId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("file is required and must not be empty");
        }
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw new IllegalArgumentException("File exceeds the " + (MAX_UPLOAD_BYTES / (1024 * 1024))
                    + "MB upload limit: " + file.getOriginalFilename() + " (" + file.getSize() + " bytes)");
        }
        String originalName = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? "upload" : file.getOriginalFilename();
        String extension = KbUploadedFileTypes.extensionOf(originalName);
        if (!KbUploadedFileTypes.ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported file type '" + extension
                    + "' — only " + KbUploadedFileTypes.ALLOWED_EXTENSIONS + " are accepted");
        }

        Path kbDir = uploadsRoot.resolve(kbId.toString()).normalize();
        try {
            Files.createDirectories(kbDir);
            String storedFilename = UUID.randomUUID() + "-" + sanitize(originalName);
            Path target = kbDir.resolve(storedFilename).normalize();
            if (!target.startsWith(kbDir)) {
                // Defensive only — sanitize() already strips path separators/traversal characters,
                // but never trust a client-supplied filename enough to skip this check.
                throw new IllegalArgumentException("Invalid file name: " + originalName);
            }
            file.transferTo(target);
            String sha256 = keepBlob(kbId, target);
            return new StoredFile(target.toString(), originalName, extension, file.getSize(), sha256);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to store uploaded file: " + e.getMessage(), e);
        }
    }

    /**
     * Copies a stored upload into {@code targetKbId}'s own directory, keeping its stored file name
     * (that name is the source's environment-independent identity in the gitless fork/merge engine,
     * see {@code KbSourceKeys#sourceKey}), and returns the copy's absolute path — the new
     * {@code kb_sources.uri}. Used by an environment fork and a gitless merge so a copied KB never
     * points at another KB's files (deleting the original source then broke the fork).
     *
     * <p>Returns {@code sourceUri} unchanged when it isn't a file this service manages (outside the
     * uploads root) or when it no longer exists on disk — nothing to copy; ingestion reports the
     * missing file the same way it would have before. The source is resolved through {@link
     * #resolveStoredFile} (symlinks followed, must stay inside the uploads root), so an outside file
     * can never be copied into the uploads root this way. A same-named file already present in the
     * target directory is reused (re-merging the same source is idempotent).
     */
    public String copyIntoKnowledgeBase(UUID targetKbId, String sourceUri) {
        if (sourceUri == null || sourceUri.isBlank()) {
            return sourceUri;
        }
        Path source;
        try {
            source = resolveStoredFile(sourceUri);
        } catch (IllegalStateException e) {
            // Outside the uploads root (incl. via a symlink), or missing: never copy it in.
            log.warn("Upload source {} is not a stored file under {} - not copying it ({})", sourceUri, uploadsRoot, e.getMessage());
            return sourceUri;
        }
        Path kbDir = uploadsRoot.resolve(targetKbId.toString()).normalize();
        Path target = kbDir.resolve(source.getFileName().toString()).normalize();
        if (!target.startsWith(kbDir)) {
            return sourceUri;
        }
        try {
            if (Files.exists(target) && Files.isSameFile(target, source)) {
                return target.toString();
            }
            Files.createDirectories(kbDir);
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(source, target);
            }
            return target.toString();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to copy uploaded file: " + e.getMessage(), e);
        }
    }

    /**
     * {@link #copyIntoKnowledgeBase(UUID, String)}, falling back to the project's blob when the
     * source file is gone: a declared upload is never silently dropped while its bytes exist.
     */
    public String copyIntoKnowledgeBase(UUID targetKbId, String sourceUri, String sha256) {
        String copied = copyIntoKnowledgeBase(targetKbId, sourceUri);
        if (sourceUri == null || sourceUri.isBlank()) {
            return copied;
        }
        Path target = null;
        try {
            target = resolveStoredFile(copied);
        } catch (IllegalStateException missing) {
            // not copied: try the blob below
        }
        if (target != null && target.getParent().getFileName().toString().equals(targetKbId.toString())) {
            keepBlob(targetKbId, target);
            return copied;
        }
        String name;
        try {
            name = Path.of(sourceUri).getFileName().toString();
        } catch (RuntimeException e) {
            return copied;
        }
        return restoreFromBlob(targetKbId, name, sha256).orElse(copied);
    }

    /**
     * Puts upload {@code storedName} back into {@code kbId}'s directory from its project's blob
     * {@code sha256} when it isn't there. Empty when the name isn't a plain file name, the hash is
     * malformed, the KB's project can't be resolved, or no such blob exists (an upload made before
     * blobs existed, or in another project). The blob is re-hashed first; a mismatch is refused.
     *
     * @return the file's absolute path (the {@code kb_sources.uri} to store)
     */
    public Optional<String> restoreFromBlob(UUID kbId, String storedName, String sha256) {
        if (kbId == null || storedName == null || sha256 == null || !SHA256.matcher(sha256).matches()
                || storedName.isBlank() || storedName.contains("/") || storedName.contains("\\")
                || storedName.equals(".") || storedName.equals("..") || storedName.indexOf(0) >= 0) {
            return Optional.empty();
        }
        Path kbDir = uploadsRoot.resolve(kbId.toString()).normalize();
        Path target = kbDir.resolve(storedName).normalize();
        if (!kbDir.equals(target.getParent())) {
            return Optional.empty();
        }
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.of(target.toString());
        }
        Path blob = blobPath(kbId, sha256);
        if (blob == null || !Files.isRegularFile(blob, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            if (!sha256.equals(sha256Of(blob))) {
                log.warn("Upload blob {} does not match its name - not restoring {}", blob, storedName);
                return Optional.empty();
            }
            Files.createDirectories(kbDir);
            Files.copy(blob, target);
            log.info("Restored upload {} of knowledge base {} from blob {}", storedName, kbId, sha256);
            return Optional.of(target.toString());
        } catch (FileAlreadyExistsException e) {
            return Optional.of(target.toString());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to restore uploaded file: " + e.getMessage(), e);
        }
    }

    /**
     * Hashes {@code file} (bytes) and keeps a copy as the KB's project blob. Best effort: returns the
     * hash even when the blob can't be written (logged), null only when the file can't be read.
     */
    public String keepBlob(UUID kbId, Path file) {
        String sha256;
        try {
            sha256 = sha256Of(file);
        } catch (IOException e) {
            log.warn("Could not hash upload {}: {}", file, e.getMessage());
            return null;
        }
        Path blob = blobPath(kbId, sha256);
        if (blob != null && !Files.exists(blob, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectories(blob.getParent());
                Path tmp = Files.createTempFile(blob.getParent(), sha256, ".tmp");
                Files.copy(file, tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, blob, StandardCopyOption.ATOMIC_MOVE);
            } catch (FileAlreadyExistsException e) {
                // another writer stored the same content first
            } catch (IOException e) {
                log.warn("Could not keep blob {} for upload {}: {}", sha256, file, e.getMessage());
            }
        }
        return sha256;
    }

    /** {@code <root>/blobs/<projectId>/<sha256>}, or null when the KB's project can't be resolved. */
    Path blobPath(UUID kbId, String sha256) {
        if (knowledgeBaseRepository == null || environmentRepository == null || kbId == null) {
            return null;
        }
        UUID projectId = knowledgeBaseRepository.findById(kbId)
                .flatMap(kb -> environmentRepository.findById(kb.getEnvironmentId()))
                .map(EnvironmentEntity::getProjectId)
                .orElse(null);
        return projectId == null ? null : uploadsRoot.resolve(BLOBS_DIR).resolve(projectId.toString()).resolve(sha256);
    }

    static String sha256Of(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The absolute, normalized uploads root (its real path when it exists). */
    public Path uploadsRoot() {
        return uploadsRoot;
    }

    /**
     * Resolves a stored {@code UPLOADED_OBJECT} source uri to the regular file it names, and
     * refuses anything that isn't really inside the uploads root: the path is made absolute,
     * normalized ({@code ..} collapsed) and then {@link Path#toRealPath real-pathed} (every symlink
     * followed), and that real path must still be under the real uploads root. This is the read-
     * side guard against a {@code kb_sources.uri} pointing anywhere else on the server's disk (an
     * old row written before {@code KbSourceService} stopped accepting {@code UPLOADED_OBJECT}
     * from the JSON API, or a symlink planted under the root).
     *
     * @throws IllegalStateException when the file is outside the uploads root, missing, or not a
     *         regular file
     */
    public Path resolveStoredFile(String uri) {
        if (uri == null || uri.isBlank() || uri.indexOf('\0') >= 0) {
            throw new IllegalStateException("Uploaded source has no stored file path");
        }
        Path candidate;
        try {
            candidate = Path.of(uri).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new IllegalStateException("Uploaded source path is invalid");
        }
        Path realRoot = realUploadsRoot();
        if (!candidate.startsWith(uploadsRoot) && !candidate.startsWith(realRoot)) {
            throw new IllegalStateException("Uploaded source path is outside the uploads directory");
        }
        Path real;
        try {
            real = candidate.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("Uploaded file no longer exists on disk");
        }
        if (!real.startsWith(realRoot) || real.equals(realRoot)) {
            throw new IllegalStateException("Uploaded source path resolves outside the uploads directory");
        }
        if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("Uploaded source is not a regular file");
        }
        return real;
    }

    private Path realUploadsRoot() {
        try {
            return uploadsRoot.toRealPath();
        } catch (IOException e) {
            return uploadsRoot;
        }
    }

    /**
     * Best effort: removes a knowledge base's own upload directory (its uploaded source files), e.g.
     * when its environment is deleted. Never throws; failures are logged.
     */
    public void deleteKnowledgeBaseFiles(UUID kbId) {
        Path kbDir = uploadsRoot.resolve(kbId.toString()).normalize();
        if (!kbDir.startsWith(uploadsRoot) || kbDir.equals(uploadsRoot) || !Files.isDirectory(kbDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(kbDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Could not delete upload {}: {}", path, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("Could not delete uploads of knowledge base {}: {}", kbId, e.getMessage());
        }
    }

    private static String sanitize(String filename) {
        String base = filename.replaceAll("[/\\\\]", "_");
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        return base.isBlank() ? "upload" : base;
    }
}
