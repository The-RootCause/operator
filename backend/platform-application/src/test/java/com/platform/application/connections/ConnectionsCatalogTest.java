package com.platform.application.connections;

import com.platform.application.connections.reranker.RerankerFields;
import com.platform.application.connections.reranker.RerankerModels;
import com.platform.application.connections.vectordb.VectorDatabaseFields;
import com.platform.domain.integration.RerankerProvider;
import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;
import com.platform.langchain4j.integration.ScoringModelFactoryImpl;
import com.platform.langchain4j.integration.adapters.ScoringAdapter;
import com.platform.langchain4j.integration.adapters.VectorStoreAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The catalog tells the truth: a provider is GA exactly when an adapter bean exists for it, every
 * provider has fields (and reranker model cards), and the order is the design's providers first,
 * then the extras alphabetically.
 */
class ConnectionsCatalogTest {

    private final ConnectionsCatalog catalog = new ConnectionsCatalog();

    @SuppressWarnings("unchecked")
    private static <T> List<T> beans(Class<T> type) {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(type));
        return scanner.findCandidateComponents("com.platform.langchain4j.integration.adapters").stream().map(bd -> {
            try {
                return (T) Class.forName(bd.getBeanClassName()).getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    @Test
    void vectorDatabases_gaExactlyWhenAnAdapterExists_andFieldsForAll() {
        EmbeddingStoreFactoryImpl factory = new EmbeddingStoreFactoryImpl(null, beans(VectorStoreAdapter.class));
        for (ConnectionsCatalog.Entry entry : catalog.entries()) {
            if (entry.type() != ConnectionType.VECTOR_DATABASE) {
                continue;
            }
            VectorDatabaseProvider provider = VectorDatabaseProvider.valueOf(entry.provider());
            assertThat(factory.supports(provider)).as(entry.provider()).isEqualTo(entry.status() == ConnectionsCatalog.Status.GA);
            assertThat(VectorDatabaseFields.forProvider(provider)).as(entry.provider()).isNotEmpty();
            assertThat(entry.tagline().split(" ")).hasSizeBetween(1, 6);
            assertThat(entry.docsUrl()).startsWith("https://");
        }
    }

    @Test
    void rerankers_gaExactlyWhenAnAdapterExists_andModelCardsForAll() {
        ScoringModelFactoryImpl factory = new ScoringModelFactoryImpl(beans(ScoringAdapter.class));
        for (ConnectionsCatalog.Entry entry : catalog.entries()) {
            if (entry.type() != ConnectionType.RERANKER) {
                continue;
            }
            RerankerProvider provider = RerankerProvider.valueOf(entry.provider());
            assertThat(factory.supports(provider)).as(entry.provider()).isEqualTo(entry.status() == ConnectionsCatalog.Status.GA);
            assertThat(RerankerModels.forProvider(provider)).isNotEmpty();
            assertThat(RerankerFields.forProvider(provider)).isNotEmpty();
        }
    }

    @Test
    void order_designProvidersFirst_thenExtrasAlphabetically() {
        List<String> vector = catalog.entries().stream().filter(e -> e.type() == ConnectionType.VECTOR_DATABASE)
                .map(ConnectionsCatalog.Entry::provider).toList();
        assertThat(vector.subList(0, 4)).containsExactly("PINECONE", "QDRANT", "WEAVIATE", "PGVECTOR");
        List<String> extraNames = catalog.entries().stream().filter(e -> e.type() == ConnectionType.VECTOR_DATABASE)
                .skip(4).map(e -> e.name().toLowerCase(Locale.ROOT)).toList();
        assertThat(extraNames).isSorted();

        List<String> rerankers = catalog.entries().stream().filter(e -> e.type() == ConnectionType.RERANKER)
                .map(ConnectionsCatalog.Entry::provider).toList();
        assertThat(rerankers.subList(0, 4)).containsExactly("COHERE", "VOYAGE", "JINA", "CUSTOM_HTTP");
        assertThat(catalog.find(ConnectionType.VECTOR_DATABASE, "QDRANT").orElseThrow().tagline()).isEqualTo("Cloud or self-hosted");
    }
}
