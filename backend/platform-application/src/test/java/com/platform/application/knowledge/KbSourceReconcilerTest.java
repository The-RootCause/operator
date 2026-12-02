package com.platform.application.knowledge;

import com.platform.application.config.KbUploadsProperties;
import com.platform.application.config.TestProperties;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.sync.ParsedKbSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** kb.yaml {@code sources:} reconcile into kb_sources: add, remove, checksum update, uploads only when stored. */
class KbSourceReconcilerTest {

    @TempDir
    Path uploads;

    private KbSourceRepository repository;
    private KbSourceReconciler reconciler;
    private KnowledgeBaseEntity kb;
    private final List<KbSourceEntity> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(KbSourceRepository.class);
        kb = KnowledgeBaseEntity.builder().id(UUID.randomUUID()).environmentId(UUID.randomUUID()).slug("faq").build();
        when(repository.findByKnowledgeBaseId(kb.getId())).thenAnswer(i -> List.copyOf(rows));
        when(repository.save(any(KbSourceEntity.class))).thenAnswer(i -> i.getArgument(0));
        // Public test hostnames resolve to a public address in this fake resolver.
        KnowledgeSourceUrlPolicy policy = new KnowledgeSourceUrlPolicy(false, host -> new java.net.InetAddress[] {java.net.InetAddress.getByAddress(new byte[] {93, 84, 16, 34})});
        reconciler = new KbSourceReconciler(repository, new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", uploads.toString())), null, null), policy,
                com.platform.application.TestProviders.empty());
    }

    private KbSourceEntity row(String type, String uri, String checksum) {
        KbSourceEntity e = KbSourceEntity.builder().id(UUID.randomUUID()).knowledgeBaseId(kb.getId())
                .sourceType(type).uri(uri).checksum(checksum).build();
        rows.add(e);
        return e;
    }

    @Test
    void readUsesEnvironmentIndependentRefs() {
        row("UPLOADED_OBJECT", uploads.resolve(kb.getId().toString()).resolve("a1-guide.pdf").toString(), "c1");
        row("URL", "https://docs.example.test/faq", null);

        assertThat(reconciler.read(kb.getId())).containsExactly(
                new ParsedKbSource("upload", "a1-guide.pdf", "c1"),
                new ParsedKbSource("url", "https://docs.example.test/faq", null));
    }

    @Test
    void addsRemovesAndUpdatesAndMarksReindex() throws Exception {
        KbSourceEntity stale = row("URL", "https://docs.example.test/old", null);
        KbSourceEntity kept = row("GIT_FILE", "docs/policies.md", "old-sum");
        Path kbDir = Files.createDirectories(uploads.resolve(kb.getId().toString()));
        Files.writeString(kbDir.resolve("b2-manual.md"), "# Manual");

        List<String> skipped = reconciler.reconcile(kb, List.of(
                new ParsedKbSource("git_file", "docs/policies.md", "new-sum"),
                new ParsedKbSource("url", "https://docs.example.test/new", null),
                new ParsedKbSource("upload", "b2-manual.md", null),
                new ParsedKbSource("upload", "not-here.pdf", null),
                new ParsedKbSource("upload", "../escape.md", null)));

        verify(repository).delete(stale);
        assertThat(kept.getChecksum()).isEqualTo("new-sum");
        ArgumentCaptor<KbSourceEntity> saved = ArgumentCaptor.forClass(KbSourceEntity.class);
        verify(repository, org.mockito.Mockito.atLeast(3)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(KbSourceEntity::getUri)
                .contains("https://docs.example.test/new", kbDir.resolve("b2-manual.md").toString());
        assertThat(skipped).hasSize(2);
        assertThat(kb.isNeedsReindex()).isTrue();
    }

    /** A merged kb.yaml lists an upload made in another environment: its bytes come from the project's blob. */
    @Test
    void anUploadMissingHereIsRestoredFromTheProjectBlob() throws Exception {
        UUID projectId = UUID.randomUUID();
        UUID otherKbId = UUID.randomUUID();
        var kbs = mock(com.platform.persistence.jpa.repository.KnowledgeBaseRepository.class);
        var envs = mock(com.platform.persistence.jpa.repository.EnvironmentRepository.class);
        KbUploadStorageService storage = new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", uploads.toString())), kbs, envs);
        when(kbs.findById(any())).thenAnswer(i -> java.util.Optional.of(KnowledgeBaseEntity.builder()
                .id(i.getArgument(0)).environmentId(kb.getEnvironmentId()).build()));
        when(envs.findById(kb.getEnvironmentId())).thenReturn(java.util.Optional.of(
                com.platform.persistence.jpa.entity.EnvironmentEntity.builder().id(kb.getEnvironmentId()).projectId(projectId).build()));
        reconciler = new KbSourceReconciler(repository, storage, new KnowledgeSourceUrlPolicy(false, host -> new java.net.InetAddress[0]),
                com.platform.application.TestProviders.empty());
        KbUploadStorageService.StoredFile stored = storage.store(otherKbId,
                new org.springframework.mock.web.MockMultipartFile("file", "guide.md", "text/markdown", "# Guide".getBytes()));
        String name = Path.of(stored.absolutePath()).getFileName().toString();

        List<String> skipped = reconciler.reconcile(kb, List.of(new ParsedKbSource("upload", name, stored.sha256())));

        assertThat(skipped).isEmpty();
        Path restored = uploads.resolve(kb.getId().toString()).resolve(name);
        assertThat(Files.readString(restored)).isEqualTo("# Guide");
        ArgumentCaptor<KbSourceEntity> saved = ArgumentCaptor.forClass(KbSourceEntity.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getChecksum()).isEqualTo(stored.sha256());
    }

    @Test
    void identicalListIsANoOp() {
        row("URL", "https://docs.example.test/faq", null);

        reconciler.reconcile(kb, List.of(new ParsedKbSource("url", "https://docs.example.test/faq", null)));

        verify(repository, never()).save(any());
        verify(repository, never()).delete(any());
        assertThat(kb.isNeedsReindex()).isFalse();
    }
}
