package com.platform.application.connections.reranker;

import com.platform.application.connections.vectordb.VectorDatabaseFields;
import com.platform.application.connections.vectordb.VectorDatabaseFields.Field;
import com.platform.domain.integration.RerankerProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * Provider fields of a reranker ({@code config}), plus one {@code type: "credential"} entry describing
 * the Credentials step for that provider ({@code GET /api/v1/rerankers/catalog/{provider}/fields}).
 * Keys are what the provider's {@code ScoringAdapter} reads.
 */
public final class RerankerFields {

    private RerankerFields() {
    }

    public static List<Field> forProvider(RerankerProvider provider) {
        List<Field> f = new ArrayList<>();
        switch (provider) {
            case COHERE -> {
                f.add(new Field("baseUrl", "Base URL", "url", false, "https://api.cohere.ai/v1/", "Override for a proxy.", null, null));
                f.add(credential("API key", true));
            }
            case VOYAGE -> {
                f.add(new Field("baseUrl", "Base URL", "url", false, "https://api.voyageai.com/v1/", "Override for a proxy.", null, null));
                f.add(credential("API key", true));
            }
            case JINA -> {
                f.add(new Field("baseUrl", "Base URL", "url", false, "https://api.jina.ai/", "Override for a proxy.", null, null));
                f.add(credential("API key", true));
            }
            case CUSTOM_HTTP -> {
                f.add(new Field("url", "Endpoint URL", "url", true, "https://rerank.acme.internal/score",
                        "POST {query, documents[], model} → {scores[]}, Cohere/Jina {results[{index, relevance_score}]} or TEI [{index, score}].", null, null));
                f.add(new Field("requestFormat", "Request format", "select", false, null,
                        "TEI's /rerank expects {query, texts[]}; everything else takes {query, documents[], model}.",
                        List.of(new VectorDatabaseFields.Option("documents", "query + documents (default)"),
                                new VectorDatabaseFields.Option("tei", "query + texts (Hugging Face TEI)")),
                        "documents"));
                f.add(credential("Bearer token", false));
            }
            case WATSONX -> {
                f.add(new Field("baseUrl", "Region URL", "url", false, "https://us-south.ml.cloud.ibm.com", null, null,
                        "https://us-south.ml.cloud.ibm.com"));
                f.add(new Field("projectId", "Project id", "text", true, "a1b2c3…", null, null, null));
                f.add(credential("IBM Cloud API key", true));
            }
            case VERTEX_AI -> {
                f.add(new Field("projectId", "Project id", "text", true, "acme-prod", null, null, null));
                f.add(new Field("projectNumber", "Project number", "text", true, "123456789012", null, null, null));
                f.add(new Field("location", "Location", "text", false, "global", null, null, "global"));
                f.add(new Field("credentialRef", "Credentials", "credential", false, null,
                        "Uses the backend's Google Application Default Credentials (GOOGLE_APPLICATION_CREDENTIALS).", null, null));
            }
            case ONNX_LOCAL -> {
                f.add(new Field("modelPath", "Model path", "text", true, "/models/ms-marco-MiniLM-L-6-v2/model.onnx",
                        "ONNX cross-encoder file on the backend host/container.", null, null));
                f.add(new Field("tokenizerPath", "Tokenizer path", "text", true, "/models/ms-marco-MiniLM-L-6-v2/tokenizer.json", null, null, null));
            }
            case XINFERENCE -> {
                f.add(new Field("baseUrl", "Base URL", "url", true, "http://xinference:9997", null, null, null));
                f.add(credential("API key", false));
            }
        }
        return f;
    }

    public static List<Field> configFields(RerankerProvider provider) {
        return forProvider(provider).stream().filter(f -> !"credential".equals(f.type())).toList();
    }

    private static Field credential(String label, boolean required) {
        return new Field("credentialRef", label, "credential", required, "secrets.MY_KEY", null, null, null);
    }
}
