package com.platform.langchain4j.assembly;

import com.google.auth.oauth2.GoogleCredentials;
import com.platform.domain.ModelConfig;
import com.platform.langchain4j.util.JsonNodes;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiStreamingChatModel;
import dev.langchain4j.model.huggingface.HuggingFaceEmbeddingModel;
import dev.langchain4j.model.mistralai.MistralAiChatModel;
import dev.langchain4j.model.mistralai.MistralAiEmbeddingModel;
import dev.langchain4j.model.mistralai.MistralAiStreamingChatModel;
import dev.langchain4j.model.vertexai.VertexAiEmbeddingModel;
import dev.langchain4j.model.vertexai.gemini.VertexAiGeminiChatModel;
import dev.langchain4j.model.vertexai.gemini.VertexAiGeminiStreamingChatModel;
import dev.langchain4j.model.watsonx.WatsonxChatModel;
import dev.langchain4j.model.watsonx.WatsonxEmbeddingModel;
import dev.langchain4j.model.watsonx.WatsonxStreamingChatModel;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Builders for the language-model providers added with language-model connections: Google AI
 * Gemini, Mistral AI, Vertex AI (Gemini chat + text embeddings), IBM watsonx and the Hugging Face
 * embedding client. {@code ChatModelFactoryImpl} and {@code EmbeddingModelFactoryImpl} dispatch
 * here so their original provider paths stay untouched. Every builder call is a plain LangChain4j
 * 1.20.0 module API; params come from {@code ModelConfig.params()}, which a connection save fills
 * in (baseUrl, project, region/location, maxTokens, timeoutSeconds).
 */
final class ExtraProviderModels {

    static final String DEFAULT_VERTEX_LOCATION = "us-central1";
    static final String DEFAULT_WATSONX_URL = "https://us-south.ml.cloud.ibm.com";
    private static final String CLOUD_PLATFORM_SCOPE = "https://www.googleapis.com/auth/cloud-platform";

    private ExtraProviderModels() {
    }

    // ---- Google AI Gemini (API key) ---------------------------------------------------------------

    static ChatModel googleAiGemini(ModelConfig mc, String key, double temperature, int maxTokens, Duration timeout,
                                    List<ChatModelListener> listeners) {
        GoogleAiGeminiChatModel.GoogleAiGeminiChatModelBuilder b = GoogleAiGeminiChatModel.builder()
                .apiKey(key).modelName(mc.modelName()).temperature(temperature).maxOutputTokens(maxTokens)
                .timeout(timeout).listeners(listeners);
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    static StreamingChatModel googleAiGeminiStreaming(ModelConfig mc, String key, double temperature, int maxTokens,
                                                      Duration timeout, List<ChatModelListener> listeners) {
        GoogleAiGeminiStreamingChatModel.GoogleAiGeminiStreamingChatModelBuilder b = GoogleAiGeminiStreamingChatModel.builder()
                .apiKey(key).modelName(mc.modelName()).temperature(temperature).maxOutputTokens(maxTokens)
                .timeout(timeout).listeners(listeners);
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    static EmbeddingModel googleAiEmbedding(ModelConfig mc, String key) {
        GoogleAiEmbeddingModel.GoogleAiEmbeddingModelBuilder b = GoogleAiEmbeddingModel.builder();
        b.apiKey(key).modelName(mc.modelName()).timeout(timeoutOrDefault(mc));
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    // ---- Mistral AI ---------------------------------------------------------------------------------

    static ChatModel mistral(ModelConfig mc, String key, double temperature, int maxTokens, Duration timeout,
                             List<ChatModelListener> listeners) {
        MistralAiChatModel.MistralAiChatModelBuilder b = MistralAiChatModel.builder()
                .apiKey(key).modelName(mc.modelName()).temperature(temperature).maxTokens(maxTokens).timeout(timeout)
                .listeners(listeners);
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    static StreamingChatModel mistralStreaming(ModelConfig mc, String key, double temperature, int maxTokens,
                                               Duration timeout, List<ChatModelListener> listeners) {
        MistralAiStreamingChatModel.MistralAiStreamingChatModelBuilder b = MistralAiStreamingChatModel.builder()
                .apiKey(key).modelName(mc.modelName()).temperature(temperature).maxTokens(maxTokens).timeout(timeout)
                .listeners(listeners);
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    static EmbeddingModel mistralEmbedding(ModelConfig mc, String key) {
        MistralAiEmbeddingModel.MistralAiEmbeddingModelBuilder b = MistralAiEmbeddingModel.builder()
                .apiKey(key).modelName(mc.modelName()).timeout(timeoutOrDefault(mc));
        String baseUrl = JsonNodes.asText(mc.params(), "baseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    // ---- Vertex AI (service-account JSON or Application Default Credentials) ------------------------

    static ChatModel vertexGemini(ModelConfig mc, String serviceAccountJson, double temperature, int maxTokens,
                                  List<ChatModelListener> listeners) {
        VertexAiGeminiChatModel.VertexAiGeminiChatModelBuilder b = VertexAiGeminiChatModel.builder()
                .project(requireProject(mc)).location(location(mc)).modelName(mc.modelName())
                .temperature((float) temperature).maxOutputTokens(maxTokens).listeners(listeners);
        GoogleCredentials credentials = googleCredentials(serviceAccountJson);
        if (credentials != null) {
            b.credentials(credentials);
        }
        return b.build();
    }

    static StreamingChatModel vertexGeminiStreaming(ModelConfig mc, String serviceAccountJson, double temperature,
                                                    int maxTokens, List<ChatModelListener> listeners) {
        VertexAiGeminiStreamingChatModel.VertexAiGeminiStreamingChatModelBuilder b = VertexAiGeminiStreamingChatModel.builder()
                .project(requireProject(mc)).location(location(mc)).modelName(mc.modelName())
                .temperature((float) temperature).maxOutputTokens(maxTokens).listeners(listeners);
        GoogleCredentials credentials = googleCredentials(serviceAccountJson);
        if (credentials != null) {
            b.credentials(credentials);
        }
        return b.build();
    }

    static EmbeddingModel vertexEmbedding(ModelConfig mc, String serviceAccountJson) {
        String location = location(mc);
        VertexAiEmbeddingModel.Builder b = VertexAiEmbeddingModel.builder()
                .endpoint(location + "-aiplatform.googleapis.com:443")
                .project(requireProject(mc)).location(location).publisher("google").modelName(mc.modelName());
        GoogleCredentials credentials = googleCredentials(serviceAccountJson);
        if (credentials != null) {
            b.credentials(credentials);
        }
        return b.build();
    }

    /** Blank → null, meaning the SDK falls back to Application Default Credentials. */
    static GoogleCredentials googleCredentials(String serviceAccountJson) {
        if (serviceAccountJson == null || serviceAccountJson.isBlank()) {
            return null;
        }
        try {
            return GoogleCredentials.fromStream(new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8)))
                    .createScoped(CLOUD_PLATFORM_SCOPE);
        } catch (Exception e) {
            throw new IllegalArgumentException("VERTEX_AI credential must be a service-account JSON key file");
        }
    }

    private static String requireProject(ModelConfig mc) {
        String project = JsonNodes.asText(mc.params(), "project", null);
        if (project == null || project.isBlank()) {
            throw new IllegalArgumentException(mc.provider() + " model config requires params.project");
        }
        return project;
    }

    private static String location(ModelConfig mc) {
        return JsonNodes.asText(mc.params(), "region", JsonNodes.asText(mc.params(), "location", DEFAULT_VERTEX_LOCATION));
    }

    // ---- IBM watsonx.ai -------------------------------------------------------------------------------

    static ChatModel watsonx(ModelConfig mc, String key, double temperature, int maxTokens, Duration timeout,
                             List<ChatModelListener> listeners) {
        return WatsonxChatModel.builder()
                .baseUrl(JsonNodes.asText(mc.params(), "baseUrl", DEFAULT_WATSONX_URL))
                .apiKey(key)
                .projectId(requireProject(mc))
                .modelName(mc.modelName())
                .temperature(temperature)
                .maxOutputTokens(maxTokens)
                .timeout(timeout)
                .listeners(listeners)
                .build();
    }

    static StreamingChatModel watsonxStreaming(ModelConfig mc, String key, double temperature, int maxTokens,
                                               Duration timeout, List<ChatModelListener> listeners) {
        return WatsonxStreamingChatModel.builder()
                .baseUrl(JsonNodes.asText(mc.params(), "baseUrl", DEFAULT_WATSONX_URL))
                .apiKey(key)
                .projectId(requireProject(mc))
                .modelName(mc.modelName())
                .temperature(temperature)
                .maxOutputTokens(maxTokens)
                .timeout(timeout)
                .listeners(listeners)
                .build();
    }

    static EmbeddingModel watsonxEmbedding(ModelConfig mc, String key) {
        return WatsonxEmbeddingModel.builder()
                .baseUrl(JsonNodes.asText(mc.params(), "baseUrl", DEFAULT_WATSONX_URL))
                .apiKey(key)
                .projectId(requireProject(mc))
                .modelName(mc.modelName())
                .timeout(timeoutOrDefault(mc))
                .build();
    }

    // ---- Hugging Face embeddings (feature-extraction) -------------------------------------------------

    static EmbeddingModel huggingFaceEmbedding(ModelConfig mc, String key) {
        HuggingFaceEmbeddingModel.HuggingFaceEmbeddingModelBuilder b = HuggingFaceEmbeddingModel.builder()
                .accessToken(key).modelId(mc.modelName()).waitForModel(true).timeout(timeoutOrDefault(mc));
        String baseUrl = JsonNodes.asText(mc.params(), "embeddingBaseUrl", null);
        if (baseUrl != null) {
            b.baseUrl(baseUrl);
        }
        return b.build();
    }

    static Duration timeoutOrDefault(ModelConfig mc) {
        return ChatModelFactoryImpl.timeoutOf(mc);
    }
}
