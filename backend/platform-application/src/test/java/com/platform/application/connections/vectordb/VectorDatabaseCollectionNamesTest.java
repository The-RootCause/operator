package com.platform.application.connections.vectordb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.connections.ConnectionSupport;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.connections.vectordb.VectorDatabaseService.EnvironmentColumn;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.langchain4j.integration.EmbeddingStoreFactory;
import com.platform.langchain4j.integration.adapters.PineconeAdapter;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbDocumentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.VectorDatabaseConnectionRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The wizard previewed Pinecone's per-environment collections as {@code x__main} while the test
 * created {@code x-main}. The preview now comes from the same naming + provider normalization the
 * test, save and runtime use.
 */
class VectorDatabaseCollectionNamesTest {

    @Test
    void namesAreTheOnesTheStoreActuallyGets() {
        UUID projectId = UUID.randomUUID();
        CredentialRefResolver credentials = mock(CredentialRefResolver.class);
        EnvironmentEntity main = EnvironmentEntity.builder().id(UUID.randomUUID()).name("Main").branchName("main").build();
        EnvironmentEntity qa = EnvironmentEntity.builder().id(UUID.randomUUID()).name("QA Env").branchName("qa_env").build();
        when(credentials.environments(projectId)).thenReturn(List.of(main, qa));
        EmbeddingStoreFactory factory = mock(EmbeddingStoreFactory.class);
        PineconeAdapter pinecone = new PineconeAdapter();
        when(factory.normalizeCollection(eq(VectorDatabaseProvider.PINECONE), anyString()))
                .thenAnswer(inv -> pinecone.normalizeCollection(inv.getArgument(1)));
        VectorDatabaseService service = new VectorDatabaseService(mock(VectorDatabaseConnectionRepository.class),
                mock(KnowledgeBaseRepository.class), mock(KbSourceRepository.class), mock(KbDocumentRepository.class),
                mock(EnvironmentRepository.class), credentials, new TestRunRegistry(), new ConnectionsCatalog(),
                mock(ConnectionSupport.class), factory, mock(GitChangeProposalService.class), new ObjectMapper());

        List<EnvironmentColumn> names = service.collectionNames(projectId, "pinecone", " Support-KB ", true);

        assertThat(names).extracting(EnvironmentColumn::collectionName).containsExactly("support-kb-main", "support-kb-qa-env");
        assertThat(service.collectionNames(projectId, "PINECONE", "support-kb", false))
                .extracting(EnvironmentColumn::collectionName).containsExactly("support-kb", "support-kb");
        assertThat(service.collectionNames(projectId, "PINECONE", " ", true)).isEmpty();
    }
}
