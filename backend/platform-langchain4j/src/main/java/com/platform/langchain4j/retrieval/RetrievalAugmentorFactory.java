package com.platform.langchain4j.retrieval;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.transformer.QueryTransformer;

import java.util.List;

/**
 * Builds the {@link RetrievalAugmentor} that {@code AiServices} plugs in via
 * {@code AiServices.retrievalAugmentor(...)} instead of the single-retriever
 * {@code AiServices.contentRetriever(...)} shortcut, per the
 * <a href="https://docs.langchain4j.dev/tutorials/rag">RAG tutorial</a>'s recommended pipeline:
 *
 * <ul>
 *   <li><b>Query transformation</b> — {@code CompressingQueryTransformer} rewrites the latest user
 *       message into a standalone query using the chat history, so a follow-up like "what about
 *       pricing for that?" embeds as a self-contained query instead of the ambiguous raw text. This
 *       matters here because {@code TurnContextAssembler} already wires a multi-turn
 *       {@code ChatMemory} into every {@code Assistant} — without compression, every retrieval after
 *       the first turn would search on an under-specified query.
 *   <li><b>Multi-retriever fusion</b> — when an agent has more than one linked knowledge base, a
 *       {@code DefaultQueryRouter} fans the (compressed) query out to every retriever and a
 *       {@code DefaultContentAggregator} fuses the per-retriever result lists (reciprocal rank
 *       fusion + de-duplication) instead of naive concatenation.
 * </ul>
 *
 * <p>Per-knowledge-base metadata filtering (also documented on that page) is intentionally not
 * wired here: each {@link KnowledgeRetrieverFactory}-built retriever already points at its own
 * dedicated pgvector table ({@code knowledge_base.vectorStoreRef()}), so tenant/KB isolation is
 * achieved at the table level rather than needing a {@code metadataKey(...)} filter on a shared
 * table.
 */
public interface RetrievalAugmentorFactory {

    /**
     * @param retrievers            one {@link ContentRetriever} per linked knowledge base for this
     *                              agent turn; never null, but may be empty (caller should skip
     *                              calling this method in that case rather than pass an empty list)
     * @param queryCompressionModel a live {@link ChatModel} used only to rewrite the query — the
     *                              same model config already resolved for the turn's main chat model
     *                              is reused, since a dedicated "utility model" concept doesn't exist
     *                              in this platform yet
     */
    RetrievalAugmentor create(List<ContentRetriever> retrievers, ChatModel queryCompressionModel);

    /**
     * {@link #create(List, ChatModel)} with an agent-level query transformer
     * ({@code runtime.retrieval.queryTransform}) in place of the default compressing one; a
     * {@code null} transformer is exactly {@link #create(List, ChatModel)}.
     */
    default RetrievalAugmentor create(List<ContentRetriever> retrievers, ChatModel queryCompressionModel,
                                      QueryTransformer queryTransformer) {
        return create(retrievers, queryCompressionModel);
    }
}
