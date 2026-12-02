package com.platform.application.connections.reranker;

import com.platform.domain.integration.RerankerProvider;

import java.util.List;

/** Static model cards per reranker provider ({@code GET /api/v1/rerankers/catalog/{provider}/models}). */
public final class RerankerModels {

    public record ModelCard(String id, String description) {
    }

    private RerankerModels() {
    }

    public static List<ModelCard> forProvider(RerankerProvider provider) {
        return switch (provider) {
            case COHERE -> List.of(
                    new ModelCard("rerank-v3.5", "100+ languages. Best when customers write in more than English."),
                    new ModelCard("rerank-english-v3.0", "English only, slightly faster."),
                    new ModelCard("rerank-multilingual-v3.0", "Previous multilingual generation."));
            case VOYAGE -> List.of(
                    new ModelCard("rerank-2", "Highest quality, multilingual, long documents (up to 16k tokens)."),
                    new ModelCard("rerank-2-lite", "Faster and cheaper, a little less accurate."));
            case JINA -> List.of(
                    new ModelCard("jina-reranker-v2-base-multilingual", "Open weights, 100+ languages, fast."),
                    new ModelCard("jina-reranker-m0", "Multimodal and multilingual, best quality."),
                    new ModelCard("jina-colbert-v2", "Late-interaction model, good for long passages."));
            case CUSTOM_HTTP -> List.of(
                    new ModelCard("custom", "Whatever your endpoint serves. Sent as \"model\" in the request body."));
            case WATSONX -> List.of(
                    new ModelCard("cross-encoder/ms-marco-minilm-l-12-v2", "Fast English cross-encoder hosted in watsonx.ai."));
            case VERTEX_AI -> List.of(
                    new ModelCard("semantic-ranker-512@latest", "Google's default semantic ranker, 512-token records."),
                    new ModelCard("semantic-ranker-fast-004", "Lower latency, slightly less accurate."));
            case ONNX_LOCAL -> List.of(
                    new ModelCard("ms-marco-MiniLM-L-6-v2", "Small English cross-encoder; runs on CPU inside the backend."),
                    new ModelCard("bge-reranker-base", "Multilingual-ish, larger and slower."));
            case XINFERENCE -> List.of(
                    new ModelCard("bge-reranker-v2-m3", "Multilingual open-weight reranker."));
        };
    }
}
