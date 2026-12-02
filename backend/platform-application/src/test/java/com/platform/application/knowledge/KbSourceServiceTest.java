package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.knowledge.KbSourceService.BatchItemResult;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers the new batch-URL-source creation ({@link KbSourceService#createBatch}) — specifically
 * that one malformed/bad entry in a batch fails only that entry, never the whole batch (the
 * feature's own "a batch of 50 URLs shouldn't all fail because one is malformed" requirement).
 */
class KbSourceServiceTest {

    private KbSourceService service;
    private final com.platform.application.TestProviders.Settable<com.platform.application.gitwrite.GitChangeProposalService> changeProposals =
            com.platform.application.TestProviders.settable();
    private KbSourceRepository kbSourceRepository;
    private static final UUID KB_ID = UUID.randomUUID();
    /** Offline DNS: example.com is public; IP literals resolve to themselves; postgres is a Docker-network IP. */
    static final KnowledgeSourceUrlPolicy PUBLIC_DNS_POLICY = new KnowledgeSourceUrlPolicy(false, KbSourceServiceTest::fakeDns);

    static java.net.InetAddress[] fakeDns(String host) throws java.net.UnknownHostException {
        return switch (host) {
            case "example.com", "docs.example.com" -> new java.net.InetAddress[] {java.net.InetAddress.getByName("93.184.216.34")};
            case "postgres" -> new java.net.InetAddress[] {java.net.InetAddress.getByName("172.18.0.2")};
            case "localhost" -> new java.net.InetAddress[] {java.net.InetAddress.getByName("127.0.0.1")};
            default -> {
                if (host.matches("[0-9.]+") || host.contains(":")) {
                    yield new java.net.InetAddress[] {java.net.InetAddress.getByName(host)};
                }
                throw new java.net.UnknownHostException(host);
            }
        };
    }

    @BeforeEach
    void setUp() {
        KnowledgeBaseRepository knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        kbSourceRepository = mock(KbSourceRepository.class);
        KbDocumentRepository kbDocumentRepository = mock(KbDocumentRepository.class);
        EnvironmentRepository environmentRepository = mock(EnvironmentRepository.class);
        ProjectRepository projectRepository = mock(ProjectRepository.class);
        AuditService auditService = mock(AuditService.class);
        ObjectMapper objectMapper = new ObjectMapper();

        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder()
                .id(KB_ID).environmentId(UUID.randomUUID()).slug("docs").filePath("knowledge/docs/kb.yaml").build();
        when(knowledgeBaseRepository.findById(KB_ID)).thenReturn(Optional.of(kb));
        when(environmentRepository.findById(any())).thenReturn(Optional.empty());
        when(projectRepository.findById(any())).thenReturn(Optional.empty());

        // Simulate real JPA save-assigns-id for a brand-new row.
        when(kbSourceRepository.save(any(KbSourceEntity.class))).thenAnswer(invocation -> {
            KbSourceEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });

        KbUploadStorageService uploadStorageService = mock(KbUploadStorageService.class);

        service = new KbSourceService(
                knowledgeBaseRepository, kbSourceRepository, kbDocumentRepository,
                environmentRepository, projectRepository, auditService, objectMapper, uploadStorageService, PUBLIC_DNS_POLICY,
                com.platform.application.TestProviders.empty(), changeProposals);
    }

    @Test
    void createBatch_isolatesFailuresPerUrl_doesNotFailWholeBatch() {
        List<String> urls = List.of(
                "https://example.com/good-1",
                "not-a-valid-url",
                "https://example.com/good-2",
                "ftp://example.com/wrong-scheme");

        List<BatchItemResult> results = service.createBatch(KB_ID, urls, "user-1").results();

        assertEquals(4, results.size());
        assertTrue(results.get(0).success());
        assertNotNull(results.get(0).source());
        assertNull(results.get(0).error());

        assertFalse(results.get(1).success());
        assertNull(results.get(1).source());
        assertNotNull(results.get(1).error());

        assertTrue(results.get(2).success());
        assertNotNull(results.get(2).source());

        assertFalse(results.get(3).success());
        assertNotNull(results.get(3).error());

        // Only the two valid URLs actually resulted in a saved row.
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.times(2)).save(any(KbSourceEntity.class));
    }

    @Test
    void createBatch_rejectsEmptyList() {
        assertThrows(IllegalArgumentException.class, () -> service.createBatch(KB_ID, List.of(), "user-1"));
    }

    @Test
    void createBatch_unknownKnowledgeBaseFailsFast() {
        assertThrows(IllegalArgumentException.class,
                () -> service.createBatch(UUID.randomUUID(), List.of("https://example.com/x"), "user-1"));
    }

    @Test
    void create_rejectsMalformedUrlForUrlSourceType() {
        assertThrows(IllegalArgumentException.class,
                () -> service.create(KB_ID, "URL", "not a url at all", "user-1"));
    }

    @Test
    void create_acceptsValidHttpsUrl() {
        KbSourceView view = service.create(KB_ID, "URL", "https://example.com/doc.html", "user-1").value();
        assertEquals("https://example.com/doc.html", view.uri());
    }

    @Test
    void createUploadedSource_storesFileAndRecordsUploadedObjectSourceRow() {
        org.springframework.web.multipart.MultipartFile file =
                new org.springframework.mock.web.MockMultipartFile("file", "handbook.pdf", "application/pdf", new byte[]{1, 2, 3});
        KbUploadStorageService uploadStorageService = mock(KbUploadStorageService.class);
        when(uploadStorageService.store(eq(KB_ID), any()))
                .thenReturn(new KbUploadStorageService.StoredFile("/data/kb-uploads/" + KB_ID + "/0b6f8c1e-3d2a-4c5b-9e7f-1a2b3c4d5e6f-handbook.pdf", "handbook.pdf", "pdf", 3L, null));
        KbSourceService serviceWithUploads = new KbSourceService(
                knowledgeBaseRepositoryFor(KB_ID), kbSourceRepository, mock(KbDocumentRepository.class),
                mock(EnvironmentRepository.class), mock(ProjectRepository.class), mock(AuditService.class),
                new ObjectMapper(), uploadStorageService, PUBLIC_DNS_POLICY,
                com.platform.application.TestProviders.empty(), com.platform.application.TestProviders.empty());

        KbSourceView view = serviceWithUploads.createUploadedSource(KB_ID, file, "user-1").value();

        assertEquals("UPLOADED_OBJECT", view.sourceType());
        assertEquals("/data/kb-uploads/" + KB_ID + "/0b6f8c1e-3d2a-4c5b-9e7f-1a2b3c4d5e6f-handbook.pdf", view.uri());
        assertEquals("handbook.pdf", view.displayName(), "an upload is listed under its uploaded name, not its stored one");
        org.mockito.ArgumentCaptor<KbSourceEntity> captor = org.mockito.ArgumentCaptor.forClass(KbSourceEntity.class);
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        KbSourceEntity saved = captor.getAllValues().get(captor.getAllValues().size() - 1);
        assertEquals(KB_ID, saved.getKnowledgeBaseId());
        assertEquals("UPLOADED_OBJECT", saved.getSourceType());
    }

    // --- The git change path: rows change only when the kb.yaml write is applied ---

    private com.platform.application.gitwrite.GitChangeProposalService proposalsReturning(
            com.platform.application.gitwrite.ChangeProposalResult result, java.util.List<java.util.List<com.platform.sync.ParsedKbSource>> desired) {
        var proposals = mock(com.platform.application.gitwrite.GitChangeProposalService.class);
        when(proposals.proposeKnowledgeBaseSourcesChange(eq(KB_ID), any(), any(), any())).thenAnswer(inv -> {
            desired.add(inv.getArgument(1));
            if (result instanceof com.platform.application.gitwrite.ChangeProposalResult.DirectCommit) {
                ((Runnable) inv.getArgument(3)).run();
            }
            return result;
        });
        return proposals;
    }

    @Test
    void create_asAPullRequest_writesNoRowAndProposesTheFullList() {
        KbSourceEntity existing = existingSource("URL", "https://example.com/a");
        when(kbSourceRepository.findByKnowledgeBaseId(KB_ID)).thenReturn(List.of(existing));
        java.util.List<java.util.List<com.platform.sync.ParsedKbSource>> desired = new java.util.ArrayList<>();
        changeProposals.set(proposalsReturning(
                new com.platform.application.gitwrite.ChangeProposalResult.PullRequest(4, "https://git.example.test/pr/4", "b"), desired));

        var result = service.create(KB_ID, "URL", "https://example.com/b", "user-1");

        assertEquals(null, result.value());
        assertTrue(result.change() instanceof com.platform.application.gitwrite.ChangeProposalResult.PullRequest);
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.never()).save(any(KbSourceEntity.class));
        assertEquals(List.of(new com.platform.sync.ParsedKbSource("url", "https://example.com/a", null),
                new com.platform.sync.ParsedKbSource("url", "https://example.com/b", null)), desired.get(0));
    }

    @Test
    void create_rejectsADuplicateSource() {
        KbSourceEntity existing = existingSource("URL", "https://example.com/a");
        when(kbSourceRepository.findByKnowledgeBaseId(KB_ID)).thenReturn(List.of(existing));
        com.platform.application.validation.InvalidFieldException e = assertThrows(
                com.platform.application.validation.InvalidFieldException.class,
                () -> service.create(KB_ID, "URL", "https://example.com/a", "user-1"));
        assertEquals("uri", e.field());
    }

    @Test
    void delete_asAPullRequest_keepsTheRow_directCommitRemovesIt() {
        KbSourceEntity existing = existingSource("URL", "https://example.com/a");
        when(kbSourceRepository.findByKnowledgeBaseId(KB_ID)).thenReturn(List.of(existing));
        java.util.List<java.util.List<com.platform.sync.ParsedKbSource>> desired = new java.util.ArrayList<>();
        changeProposals.set(proposalsReturning(
                new com.platform.application.gitwrite.ChangeProposalResult.PullRequest(4, "https://git.example.test/pr/4", "b"), desired));

        service.delete(KB_ID, existing.getId(), "user-1");
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.never()).deleteById(any());
        assertEquals(List.of(), desired.get(0));

        changeProposals.set(proposalsReturning(
                new com.platform.application.gitwrite.ChangeProposalResult.DirectCommit("c", "b"), desired));
        service.delete(KB_ID, existing.getId(), "user-1");
        org.mockito.Mockito.verify(kbSourceRepository).deleteById(existing.getId());
    }

    // --- Security: UPLOADED_OBJECT is upload-only (arbitrary server file read) ---

    @Test
    void create_rejectsUploadedObjectViaJsonApi() {
        com.platform.application.validation.InvalidFieldException e = assertThrows(
                com.platform.application.validation.InvalidFieldException.class,
                () -> service.create(KB_ID, "UPLOADED_OBJECT", "/etc/passwd.txt", "user-1"));
        assertEquals("sourceType", e.field());
        assertTrue(e.getMessage().contains("upload"), e.getMessage());
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.never()).save(any(KbSourceEntity.class));
    }

    @Test
    void update_rejectsChangingTypeToUploadedObject() {
        KbSourceEntity existing = existingSource("URL", "https://example.com/a");
        assertThrows(IllegalArgumentException.class,
                () -> service.update(KB_ID, existing.getId(), "UPLOADED_OBJECT", "/app/config/secret.md", "user-1"));
        assertEquals("URL", existing.getSourceType());
        assertEquals("https://example.com/a", existing.getUri());
    }

    @Test
    void update_rejectsRepointingOrRetypingAnUploadedSource() {
        KbSourceEntity existing = existingSource("UPLOADED_OBJECT", "/data/kb-uploads/" + KB_ID + "/1-a.md");
        assertThrows(IllegalArgumentException.class,
                () -> service.update(KB_ID, existing.getId(), "UPLOADED_OBJECT", "/etc/hosts.txt", "user-1"));
        assertThrows(IllegalArgumentException.class,
                () -> service.update(KB_ID, existing.getId(), "URL", "https://example.com/x", "user-1"));
        assertEquals("/data/kb-uploads/" + KB_ID + "/1-a.md", existing.getUri());
        // re-sending it unchanged is a no-op, not an error
        assertEquals(existing.getUri(),
                service.update(KB_ID, existing.getId(), "UPLOADED_OBJECT", existing.getUri(), "user-1").value().uri());
    }

    // --- Security: GIT_FILE must be repo-relative ---

    @Test
    void create_rejectsGitFilePathsThatEscapeTheRepo() {
        for (String bad : List.of("/etc/passwd", "../secrets.md", "docs/../../x.md", "docs//x.md", "./x.md",
                "C:\\x.md", "docs\\..\\x.md", "x.md?ref=other", "%2e%2e/x.md", "~/x.md")) {
            com.platform.application.validation.InvalidFieldException e = assertThrows(
                    com.platform.application.validation.InvalidFieldException.class,
                    () -> service.create(KB_ID, "GIT_FILE", bad, "user-1"), bad);
            assertEquals("uri", e.field());
        }
        assertEquals("knowledge/docs/faq.md", service.create(KB_ID, "GIT_FILE", " knowledge/docs/faq.md ", "user-1").value().uri());
    }

    // --- Security: SSRF via URL sources ---

    @Test
    void create_rejectsUrlSourcesTargetingPrivateOrMetadataHosts() {
        for (String bad : List.of("http://127.0.0.1/", "http://localhost:8080/actuator", "http://169.254.169.254/latest/meta-data/",
                "http://postgres:5432", "http://[::ffff:169.254.169.254]/", "http://10.0.0.5/wiki",
                "file:///etc/passwd", "gopher://example.com/", "ftp://example.com/x", "http://user:pw@example.com/")) {
            com.platform.application.validation.InvalidFieldException e = assertThrows(
                    com.platform.application.validation.InvalidFieldException.class,
                    () -> service.create(KB_ID, "URL", bad, "user-1"), bad);
            assertEquals("uri", e.field(), bad);
        }
        org.mockito.Mockito.verify(kbSourceRepository, org.mockito.Mockito.never()).save(any(KbSourceEntity.class));
    }

    @Test
    void createBatch_reportsBlockedUrlsPerItem() {
        List<BatchItemResult> results = service.createBatch(KB_ID,
                List.of("https://docs.example.com/a", "http://169.254.169.254/", "http://postgres:5432"), "user-1").results();
        assertTrue(results.get(0).success());
        assertFalse(results.get(1).success());
        assertTrue(results.get(1).error().contains("metadata"), results.get(1).error());
        assertFalse(results.get(2).success());
        assertTrue(results.get(2).error().contains("private"), results.get(2).error());
    }

    @Test
    void update_rejectsUrlSourceRepointedAtPrivateHost() {
        KbSourceEntity existing = existingSource("URL", "https://example.com/a");
        assertThrows(com.platform.application.validation.InvalidFieldException.class,
                () -> service.update(KB_ID, existing.getId(), "URL", "http://backend:8080/actuator/env", "user-1"));
        assertEquals("https://example.com/a", existing.getUri());
    }

    private KbSourceEntity existingSource(String type, String uri) {
        KbSourceEntity existing = KbSourceEntity.builder()
                .id(UUID.randomUUID()).knowledgeBaseId(KB_ID).sourceType(type).uri(uri).build();
        when(kbSourceRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        return existing;
    }

    private static KnowledgeBaseRepository knowledgeBaseRepositoryFor(UUID kbId) {
        KnowledgeBaseRepository repo = mock(KnowledgeBaseRepository.class);
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder()
                .id(kbId).environmentId(UUID.randomUUID()).slug("docs").filePath("knowledge/docs/kb.yaml").build();
        when(repo.findById(kbId)).thenReturn(Optional.of(kb));
        return repo;
    }
}
