package com.platform.langchain4j.assembly;

import com.platform.domain.ModelConfig;
import dev.langchain4j.model.embedding.EmbeddingModel;

/**
 * Maps a {@link ModelConfig} to a concrete LangChain4j {@link EmbeddingModel}, the same shape as
 * {@link ChatModelFactory} but for the embedding side of a knowledge base's ingestion pipeline
 * (see {@code platform-application}'s {@code KnowledgeIngestionService}, the sole caller) and for
 * {@code TurnContextAssembler}'s per-turn retrieval-model construction.
 */
public interface EmbeddingModelFactory {

    EmbeddingModel createEmbeddingModel(ModelConfig modelConfig, String decryptedApiKey);
}
