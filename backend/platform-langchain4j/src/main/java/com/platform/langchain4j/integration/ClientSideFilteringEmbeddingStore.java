package com.platform.langchain4j.integration;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;

import java.util.Collection;
import java.util.List;

/**
 * Decorator for stores whose LangChain4j implementation ignores {@code EmbeddingSearchRequest.filter()}
 * (e.g. {@code WeaviateEmbeddingStore} 1.20.0-beta30 returns unfiltered results; Vespa has no
 * filter support). With a filter it over-fetches ({@code maxResults × 10}, max 500) without one and
 * applies {@link Filter#test(Object)} to each match's metadata locally — enough for the platform's
 * KB scoping inside a shared collection and the round-trip FILTER step, at the cost of recall when a
 * collection holds many other KBs' vectors.
 */
public class ClientSideFilteringEmbeddingStore implements EmbeddingStore<TextSegment> {

    private final EmbeddingStore<TextSegment> delegate;

    public ClientSideFilteringEmbeddingStore(EmbeddingStore<TextSegment> delegate) {
        this.delegate = delegate;
    }

    @Override
    public EmbeddingSearchResult<TextSegment> search(EmbeddingSearchRequest request) {
        Filter filter = request.filter();
        if (filter == null) {
            return delegate.search(request);
        }
        EmbeddingSearchRequest unfiltered = EmbeddingSearchRequest.builder()
                .queryEmbedding(request.queryEmbedding())
                .maxResults(Math.min(500, request.maxResults() * 10))
                .minScore(request.minScore())
                .build();
        List<EmbeddingMatch<TextSegment>> matches = delegate.search(unfiltered).matches().stream()
                .filter(m -> m.embedded() != null && filter.test(m.embedded().metadata()))
                .limit(request.maxResults())
                .toList();
        return new EmbeddingSearchResult<>(matches);
    }

    @Override
    public String add(Embedding embedding) {
        return delegate.add(embedding);
    }

    @Override
    public void add(String id, Embedding embedding) {
        delegate.add(id, embedding);
    }

    @Override
    public String add(Embedding embedding, TextSegment embedded) {
        return delegate.add(embedding, embedded);
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings) {
        return delegate.addAll(embeddings);
    }

    @Override
    public void addAll(List<String> ids, List<Embedding> embeddings, List<TextSegment> embedded) {
        delegate.addAll(ids, embeddings, embedded);
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings, List<TextSegment> embedded) {
        return delegate.addAll(embeddings, embedded);
    }

    @Override
    public void remove(String id) {
        delegate.remove(id);
    }

    @Override
    public void removeAll(Collection<String> ids) {
        delegate.removeAll(ids);
    }

    @Override
    public void removeAll(Filter filter) {
        delegate.removeAll(filter);
    }

    @Override
    public void removeAll() {
        delegate.removeAll();
    }
}
