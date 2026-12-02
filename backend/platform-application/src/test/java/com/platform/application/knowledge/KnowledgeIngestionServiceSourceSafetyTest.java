package com.platform.application.knowledge;

import com.platform.application.apikey.ApiKeyService;
import com.platform.application.audit.AuditService;
import com.platform.application.config.KbUploadsProperties;
import com.platform.application.config.TestProperties;
import com.platform.githubsync.client.GitHubDataApiClient;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.integration.StoreMode;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

import java.util.Map;
import javax.sql.DataSource;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Security regression for reindex: legacy {@code kb_sources} rows written before the JSON API
 * stopped accepting {@code UPLOADED_OBJECT} (any server path) and URL rows pointing at internal
 * hosts must each fail safely - refused, logged, that source marked FAILED - while the rest of the
 * reindex still completes. The refused content must never reach the embedding model.
 */
class KnowledgeIngestionServiceSourceSafetyTest {

    private static final UUID KB_ID = UUID.randomUUID();

    @TempDir Path temp;

    private KbSourceRepository sources;
    private EmbeddingModel embeddingModel;
    private KnowledgeIngestionService service;
    private KbUploadStorageService storage;

    @BeforeEach
    void setUp() {
        KnowledgeBaseRepository kbs = mock(KnowledgeBaseRepository.class);
        sources = mock(KbSourceRepository.class);
        ModelConfigRepository modelConfigs = mock(ModelConfigRepository.class);
        EmbeddingModelFactory factory = mock(EmbeddingModelFactory.class);
        KnowledgeRetrievalService retrieval = mock(KnowledgeRetrievalService.class);
        storage = new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", temp.resolve("uploads").toString())), null, null);

        UUID modelConfigId = UUID.randomUUID();
        KnowledgeBaseEntity kb = KnowledgeBaseEntity.builder().id(KB_ID).environmentId(UUID.randomUUID())
                .slug("docs").filePath("knowledge/docs/kb.yaml").embeddingModelConfigId(modelConfigId).build();
        when(kbs.findById(KB_ID)).thenReturn(Optional.of(kb));
        ModelConfigEntity modelConfig = mock(ModelConfigEntity.class);
        when(modelConfig.getId()).thenReturn(modelConfigId);
        when(modelConfigs.findById(modelConfigId)).thenReturn(Optional.of(modelConfig));

        embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.dimension()).thenReturn(4);
        when(embeddingModel.embedAll(anyList())).thenAnswer(inv -> {
            List<TextSegment> segments = inv.getArgument(0);
            List<Embedding> out = new ArrayList<>();
            segments.forEach(s -> out.add(Embedding.from(new float[] {1, 0, 0, 0})));
            return Response.from(out);
        });
        when(factory.createEmbeddingModel(any(), any())).thenReturn(embeddingModel);
        @SuppressWarnings("unchecked")
        EmbeddingStore<TextSegment> store = mock(EmbeddingStore.class);
        when(retrieval.storeFor(any(), anyInt(), any(StoreMode.class))).thenReturn(store);

        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        when(environments.findById(any())).thenReturn(Optional.empty());

        service = new KnowledgeIngestionService(kbs, sources, mock(KbDocumentRepository.class), modelConfigs,
                environments, mock(ProjectRepository.class), mock(ApiKeyService.class), factory,
                mock(GitHubDataApiClient.class), mock(AuditService.class), mock(DataSource.class), retrieval, storage,
                new KnowledgeSourceUrlPolicy(false, host -> InetAddress.getAllByName(host)),
                com.platform.application.TestProviders.empty());
    }

    private KbSourceEntity source(String type, String uri) {
        return KbSourceEntity.builder().id(UUID.randomUUID()).knowledgeBaseId(KB_ID).sourceType(type).uri(uri).build();
    }

    @Test
    void outsideRootTraversalSymlinkAndInternalUrlSourcesAreRefusedWithoutFailingTheReindex() throws Exception {
        Path secret = Files.writeString(temp.resolve("server-secret.md"), "DB_PASSWORD=hunter2");
        String good = storage.store(KB_ID, new MockMultipartFile("file", "faq.md", "text/markdown",
                "Returns are accepted within 30 days.".getBytes())).absolutePath();
        Path kbDir = Path.of(good).getParent();
        Path link = Files.createSymbolicLink(kbDir.resolve("1-link.md"), secret);
        String traversal = kbDir.resolve("..").resolve("..").resolve("server-secret.md").toString();

        List<KbSourceEntity> rows = List.of(
                source("UPLOADED_OBJECT", good),
                source("UPLOADED_OBJECT", secret.toString()),
                source("UPLOADED_OBJECT", traversal),
                source("UPLOADED_OBJECT", link.toString()),
                source("URL", "http://169.254.169.254/latest/meta-data/"),
                source("URL", "http://127.0.0.1:1/actuator/env"),
                source("URL", "file:///etc/passwd"),
                source("GIT_FILE", "../../etc/passwd"));
        when(sources.findByKnowledgeBaseId(KB_ID)).thenReturn(rows);

        KnowledgeBaseReindexResult result = service.reindex(KB_ID, "user-1");

        assertEquals("completed", result.status());
        assertEquals(1, result.sourcesProcessed());
        assertEquals(rows.size() - 1, result.sourcesFailed());
        assertTrue(result.errors().stream().allMatch(e -> e.contains("refused")), String.valueOf(result.errors()));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TextSegment>> embedded = ArgumentCaptor.forClass(List.class);
        verify(embeddingModel, atLeastOnce()).embedAll(embedded.capture());
        String everything = embedded.getAllValues().stream().flatMap(List::stream).map(TextSegment::text).reduce("", String::concat);
        assertTrue(everything.contains("30 days"));
        assertFalse(everything.contains("hunter2"), "content outside the uploads root must never be embedded");
    }
}
