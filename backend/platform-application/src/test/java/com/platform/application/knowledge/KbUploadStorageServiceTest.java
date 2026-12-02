package com.platform.application.knowledge;

import com.platform.application.config.KbUploadsProperties;
import com.platform.application.config.TestProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link KbUploadStorageService}'s validation (empty file, oversized file, unsupported
 * extension) and its actual disk-write behavior — real {@link Files} I/O against a JUnit
 * {@code @TempDir}, not mocked, since the whole point of this class is that it genuinely persists
 * bytes to disk (see its javadoc: this self-hosted stack has no S3/object-store service).
 */
class KbUploadStorageServiceTest {

    private KbUploadStorageService service;
    private Path uploadsRoot;

    @BeforeEach
    void setUp(@TempDir Path tempDir) {
        uploadsRoot = tempDir.resolve("kb-uploads");
        service = new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", uploadsRoot.toString())), null, null);
    }

    @Test
    void store_writesRealBytesToDiskUnderKbSubdirectory() {
        UUID kbId = UUID.randomUUID();
        byte[] content = "# Hello\nThis is a real markdown file.".getBytes();
        MockMultipartFile file = new MockMultipartFile("file", "notes.md", "text/markdown", content);

        KbUploadStorageService.StoredFile stored = service.store(kbId, file);

        assertEquals("md", stored.extension());
        assertEquals("notes.md", stored.originalFilename());
        assertEquals(content.length, stored.sizeBytes());

        Path storedPath = Path.of(stored.absolutePath());
        assertTrue(Files.exists(storedPath), "file must actually exist on disk: " + storedPath);
        assertTrue(storedPath.startsWith(uploadsRoot.toAbsolutePath().normalize().resolve(kbId.toString())),
                "file must be stored under the KB's own subdirectory");
        assertEquals(new String(content), assertDoesNotThrowRead(storedPath));
    }

    @Test
    void store_rejectsEmptyFile() {
        MockMultipartFile empty = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> service.store(UUID.randomUUID(), empty));
    }

    @Test
    void store_rejectsOversizedFile() {
        byte[] tooBig = new byte[(int) KbUploadStorageService.MAX_UPLOAD_BYTES + 1];
        MockMultipartFile big = new MockMultipartFile("file", "big.txt", "text/plain", tooBig);
        assertThrows(IllegalArgumentException.class, () -> service.store(UUID.randomUUID(), big));
    }

    @Test
    void store_rejectsUnsupportedExtension() {
        MockMultipartFile docx = new MockMultipartFile("file", "resume.docx", "application/vnd.msword", new byte[]{1, 2, 3});
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.store(UUID.randomUUID(), docx));
        assertTrue(ex.getMessage().contains("docx"), "error should name the rejected extension: " + ex.getMessage());
    }

    @Test
    void store_acceptsPdfTxtAndMd() {
        UUID kbId = UUID.randomUUID();
        assertEquals("pdf", service.store(kbId, new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1})).extension());
        assertEquals("txt", service.store(kbId, new MockMultipartFile("file", "b.txt", "text/plain", new byte[]{1})).extension());
        assertEquals("md", service.store(kbId, new MockMultipartFile("file", "c.md", "text/markdown", new byte[]{1})).extension());
    }

    @Test
    void store_sanitizesPathTraversalAttemptInFilename() {
        UUID kbId = UUID.randomUUID();
        MockMultipartFile malicious = new MockMultipartFile("file", "../../../etc/evil.txt", "text/plain", new byte[]{1});

        KbUploadStorageService.StoredFile stored = service.store(kbId, malicious);

        Path storedPath = Path.of(stored.absolutePath());
        assertTrue(storedPath.startsWith(uploadsRoot.toAbsolutePath().normalize().resolve(kbId.toString())),
                "a path-traversal-shaped filename must still resolve inside the KB's own subdirectory");
    }

    // --- Security: read-side containment (arbitrary server file read) ---

    @Test
    void resolveStoredFile_acceptsAFileItStored() throws Exception {
        UUID kbId = UUID.randomUUID();
        String uri = service.store(kbId, new MockMultipartFile("file", "a.md", "text/markdown", "hi".getBytes())).absolutePath();
        assertEquals(Path.of(uri).toRealPath(), service.resolveStoredFile(uri));
    }

    @Test
    void resolveStoredFile_refusesPathsOutsideTheUploadsRoot(@TempDir Path elsewhere) throws Exception {
        Path outside = Files.writeString(elsewhere.resolve("secret.md"), "top secret");
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(outside.toString()));
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile("/etc/passwd"));
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile("relative/secret.md"));
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(""));
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(null));
    }

    @Test
    void resolveStoredFile_refusesDotDotTraversalOutOfTheRoot(@TempDir Path elsewhere) throws Exception {
        Path outside = Files.writeString(uploadsRoot.getParent().resolve("outside.md"), "top secret");
        String traversal = uploadsRoot.resolve(UUID.randomUUID().toString()).resolve("..").resolve("..")
                .resolve(outside.getFileName().toString()).toString();
        assertTrue(traversal.contains(".."));
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(traversal));
        // the root itself is not a stored file either
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(uploadsRoot.toString()));
    }

    @Test
    void resolveStoredFile_refusesASymlinkInsideTheRootPointingOutside(@TempDir Path elsewhere) throws Exception {
        Path outside = Files.writeString(elsewhere.resolve("secret.md"), "top secret");
        Path kbDir = Files.createDirectories(uploadsRoot.resolve(UUID.randomUUID().toString()));
        Path link = Files.createSymbolicLink(kbDir.resolve("1-innocent.md"), outside);
        assertThrows(IllegalStateException.class, () -> service.resolveStoredFile(link.toString()));
        // and a symlinked directory
        Path dirLink = Files.createSymbolicLink(uploadsRoot.resolve("evil-dir"), elsewhere);
        assertThrows(IllegalStateException.class,
                () -> service.resolveStoredFile(dirLink.resolve("secret.md").toString()));
    }

    @Test
    void copyIntoKnowledgeBase_neverCopiesAnOutsideOrSymlinkedFileIn(@TempDir Path elsewhere) throws Exception {
        Path outside = Files.writeString(elsewhere.resolve("secret.md"), "top secret");
        UUID target = UUID.randomUUID();
        assertEquals(outside.toString(), service.copyIntoKnowledgeBase(target, outside.toString()));
        Path kbDir = Files.createDirectories(uploadsRoot.resolve(UUID.randomUUID().toString()));
        Path link = Files.createSymbolicLink(kbDir.resolve("2-innocent.md"), outside);
        assertEquals(link.toString(), service.copyIntoKnowledgeBase(target, link.toString()));
        assertTrue(!Files.exists(uploadsRoot.resolve(target.toString()).resolve("secret.md")));
        assertTrue(!Files.exists(uploadsRoot.resolve(target.toString()).resolve("2-innocent.md")));
    }

    @Test
    void copyIntoKnowledgeBase_copiesAStoredFile() throws Exception {
        String uri = service.store(UUID.randomUUID(), new MockMultipartFile("file", "a.md", "text/markdown", "hi".getBytes())).absolutePath();
        UUID target = UUID.randomUUID();
        String copied = service.copyIntoKnowledgeBase(target, uri);
        assertEquals("hi", Files.readString(Path.of(copied)));
        assertTrue(Path.of(copied).startsWith(uploadsRoot.toAbsolutePath().normalize().resolve(target.toString())));
        assertEquals(copied, service.copyIntoKnowledgeBase(target, uri), "re-copy is idempotent");
    }

    /** KB id -> project id for the blob scope (two KBs per project here). */
    private void scope(UUID projectId, UUID... kbIds) {
        var kbs = org.mockito.Mockito.mock(com.platform.persistence.jpa.repository.KnowledgeBaseRepository.class);
        var envs = org.mockito.Mockito.mock(com.platform.persistence.jpa.repository.EnvironmentRepository.class);
        org.mockito.Mockito.when(kbs.findById(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> java.util.Optional.ofNullable(
                kbProject.containsKey((UUID) inv.getArgument(0))
                        ? com.platform.persistence.jpa.entity.KnowledgeBaseEntity.builder().id(inv.getArgument(0))
                                .environmentId(kbProject.get((UUID) inv.getArgument(0))).build()
                        : null));
        org.mockito.Mockito.when(envs.findById(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> java.util.Optional.of(
                com.platform.persistence.jpa.entity.EnvironmentEntity.builder().id(inv.getArgument(0))
                        .projectId((UUID) inv.getArgument(0)).build()));
        for (UUID kbId : kbIds) {
            kbProject.put(kbId, projectId); // environment id = project id: one environment per project is enough here
        }
        service = new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", uploadsRoot.toString())), kbs, envs);
    }

    private final java.util.Map<UUID, UUID> kbProject = new java.util.HashMap<>();

    @Test
    void store_keepsAContentAddressedBlobAndReturnsItsHash() throws Exception {
        UUID project = UUID.randomUUID();
        UUID kbId = UUID.randomUUID();
        scope(project, kbId);
        KbUploadStorageService.StoredFile stored = service.store(kbId, new MockMultipartFile("file", "a.md", "text/markdown", "hello".getBytes()));
        String expected = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest("hello".getBytes()));
        assertEquals(expected, stored.sha256());
        assertEquals("hello", Files.readString(uploadsRoot.resolve("blobs").resolve(project.toString()).resolve(expected)));
    }

    @Test
    void restoreFromBlob_putsADeletedUploadBackOnlyInTheSameProject() throws Exception {
        UUID project = UUID.randomUUID();
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        UUID otherProjectKb = UUID.randomUUID();
        scope(project, source, target);
        kbProject.put(otherProjectKb, UUID.randomUUID());
        KbUploadStorageService.StoredFile stored = service.store(source, new MockMultipartFile("file", "a.md", "text/markdown", "hi".getBytes()));
        String name = Path.of(stored.absolutePath()).getFileName().toString();
        service.deleteKnowledgeBaseFiles(source);

        String copied = service.copyIntoKnowledgeBase(target, stored.absolutePath(), stored.sha256());
        assertEquals("hi", Files.readString(Path.of(copied)));
        assertEquals(name, Path.of(copied).getFileName().toString());
        assertTrue(Path.of(copied).startsWith(uploadsRoot.toAbsolutePath().normalize().resolve(target.toString())));

        assertTrue(service.restoreFromBlob(otherProjectKb, name, stored.sha256()).isEmpty(), "another project can't name the hash");
        assertTrue(service.restoreFromBlob(target, "../" + name, stored.sha256()).isEmpty());
        assertTrue(service.restoreFromBlob(UUID.randomUUID(), name, "not-a-hash").isEmpty());
        assertEquals(stored.absolutePath(), service.copyIntoKnowledgeBase(otherProjectKb, stored.absolutePath(), stored.sha256()),
                "nothing to copy or restore: the uri is returned unchanged, as before");
    }

    @Test
    void restoreFromBlob_refusesATamperedBlob() throws Exception {
        UUID project = UUID.randomUUID();
        UUID kbId = UUID.randomUUID();
        scope(project, kbId);
        KbUploadStorageService.StoredFile stored = service.store(kbId, new MockMultipartFile("file", "a.md", "text/markdown", "hi".getBytes()));
        Files.writeString(uploadsRoot.resolve("blobs").resolve(project.toString()).resolve(stored.sha256()), "changed");
        service.deleteKnowledgeBaseFiles(kbId);
        assertTrue(service.restoreFromBlob(kbId, Path.of(stored.absolutePath()).getFileName().toString(), stored.sha256()).isEmpty());
    }

    private static String assertDoesNotThrowRead(Path path) {
        try {
            return Files.readString(path);
        } catch (Exception e) {
            throw new AssertionError("failed to read back stored file", e);
        }
    }
}
