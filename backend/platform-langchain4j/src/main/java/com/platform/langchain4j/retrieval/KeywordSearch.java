package com.platform.langchain4j.retrieval;

import dev.langchain4j.rag.content.Content;

import java.util.List;
import java.util.Set;

/**
 * Keyword (full-text) search over a KB's chunks — the second retriever of hybrid mode. Only stores
 * that can run it return one ({@code EmbeddingStoreFactory#keywordSearch}); today that is Postgres
 * (the built-in pgvector store and external pgvector connections). Hits carry the store's
 * embedding id ({@code ContentMetadata.EMBEDDING_ID}) so they fuse with vector hits, and their
 * normalised rank under {@link RetrievalRelevance#KEYWORD_SCORE}.
 */
public interface KeywordSearch {

    /** Postgres' built-in text-search configurations accepted for {@code retrieval.keywordLanguage}. */
    Set<String> LANGUAGES = Set.of("simple", "arabic", "armenian", "basque", "catalan", "danish", "dutch", "english",
            "finnish", "french", "german", "greek", "hindi", "hungarian", "indonesian", "irish", "italian", "lithuanian",
            "nepali", "norwegian", "portuguese", "romanian", "russian", "serbian", "spanish", "swedish", "tamil",
            "turkish", "yiddish");

    List<Content> search(String query, int maxResults);
}
