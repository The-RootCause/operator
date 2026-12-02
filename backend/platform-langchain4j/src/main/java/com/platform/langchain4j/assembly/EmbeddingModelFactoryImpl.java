package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.util.JsonNodes;
import com.platform.langchain4j.util.OllamaUrls;
import dev.langchain4j.model.bedrock.BedrockCohereEmbeddingModel;
import dev.langchain4j.model.bedrock.BedrockTitanEmbeddingModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;

import java.util.Map;

/**
 * Sole embedding-provider switch, used both by {@code KnowledgeIngestionService} (reindex — embeds
 * a KB's documents) and {@code TurnContextAssembler} (chat-time — builds the retrieval query's
 * embedding model). Those two callers used to each carry their own independent copy of this
 * provider switch; the chat-time copy (then in {@code ChatExecutionService}) was never updated when {@code AZURE_OPENAI}
 * support was added here, so a KB using an Azure embedding model would ingest/reindex correctly
 * (real vectors, real {@code embeddingDimension}) but silently produce zero retrieval at actual
 * chat time — no error, no trace, the model just never saw the knowledge base. Fixed
 * by deleting that duplicate entirely; both callers now share this one implementation, so a
 * provider fix here can never again apply to only one of the two call sites.
 *
 * <p>{@code OPENAI}/{@code OLLAMA}/{@code OPENAI_COMPATIBLE}/{@code AZURE_OPENAI} now all share ONE
 * {@link OpenAiEmbeddingModel}-backed code path — the same unification, for the same reason and via
 * the same real, verified builder hooks ({@code customHeaders}/{@code customQueryParams}, confirmed
 * present on {@code OpenAiEmbeddingModel.Builder} in the pinned {@code langchain4j-open-ai:1.20.0}
 * jar), as {@link ChatModelFactoryImpl}'s chat-model unification — see that class's javadoc for the
 * full feasibility writeup; not repeated here. This is what let {@code langchain4j-azure-open-ai}
 * (previously needed here for {@code AzureOpenAiEmbeddingModel}) be removed from this module's
 * {@code build.gradle.kts} entirely, alongside {@link ChatModelFactoryImpl}'s removal of the same
 * dependency for chat models. {@code ANTHROPIC} has no public embeddings API at all; {@code BEDROCK}
 * embedding support remains unverified against the pinned LangChain4j BOM line (this pass only
 * verified/added {@code langchain4j-bedrock}'s chat-model classes — see {@link ChatModelFactoryImpl}
 * — not its embedding-model classes), and throws {@link UnsupportedOperationException} rather than
 * silently guessing.
 */
@Component
public class EmbeddingModelFactoryImpl implements EmbeddingModelFactory {

    private static final String DEFAULT_OLLAMA_BASE_URL = "http://localhost:11434/v1";
    private static final String OLLAMA_PLACEHOLDER_API_KEY = "ollama";
    private static final String DEFAULT_AZURE_API_VERSION = "2024-10-21";

    @Override
    public EmbeddingModel createEmbeddingModel(ModelConfig modelConfig, String decryptedApiKey) {
        return switch (modelConfig.provider()) {
            case OPENAI, OLLAMA, OPENAI_COMPATIBLE, AZURE_OPENAI ->
                    buildOpenAiCompatibleEmbeddingModel(modelConfig, decryptedApiKey);
            case ANTHROPIC -> throw unsupportedProvider("ANTHROPIC", "Anthropic has no public embeddings API");
            case BEDROCK -> bedrockEmbedding(modelConfig, decryptedApiKey);
            case GOOGLE_AI_GEMINI -> ExtraProviderModels.googleAiEmbedding(modelConfig, decryptedApiKey);
            case MISTRAL_AI -> ExtraProviderModels.mistralEmbedding(modelConfig, decryptedApiKey);
            case VERTEX_AI -> ExtraProviderModels.vertexEmbedding(modelConfig, decryptedApiKey);
            case WATSONX -> ExtraProviderModels.watsonxEmbedding(modelConfig, decryptedApiKey);
            case HUGGING_FACE -> ExtraProviderModels.huggingFaceEmbedding(modelConfig, decryptedApiKey);
        };
    }

    private static EmbeddingModel buildOpenAiCompatibleEmbeddingModel(ModelConfig modelConfig, String decryptedApiKey) {
        OpenAiEmbeddingModel.OpenAiEmbeddingModelBuilder builder = OpenAiEmbeddingModel.builder()
                .modelName(modelConfig.modelName());

        if (modelConfig.provider() == Provider.AZURE_OPENAI) {
            String endpoint = requireBaseUrl(modelConfig);
            String deploymentBaseUrl = stripTrailingSlash(endpoint) + "/openai/deployments/" + modelConfig.modelName();
            String apiVersion = JsonNodes.asText(modelConfig.params(), "apiVersion", DEFAULT_AZURE_API_VERSION);
            builder.baseUrl(deploymentBaseUrl)
                    .customHeaders(Map.of("api-key", decryptedApiKey == null ? "" : decryptedApiKey))
                    .customQueryParams(Map.of("api-version", apiVersion));
            // No .apiKey(...) call — see ChatModelFactoryImpl's javadoc for why omitting it is what
            // suppresses the default Authorization: Bearer header Azure doesn't expect.
        } else if (modelConfig.provider() == Provider.OLLAMA) {
            builder.baseUrl(OllamaUrls.openAiBase(
                    JsonNodes.asText(modelConfig.params(), "baseUrl", DEFAULT_OLLAMA_BASE_URL)))
                    .apiKey(blankToPlaceholder(decryptedApiKey));
        } else if (modelConfig.provider() == Provider.OPENAI_COMPATIBLE) {
            builder.baseUrl(requireBaseUrl(modelConfig)).apiKey(decryptedApiKey);
        } else {
            builder.apiKey(decryptedApiKey);
        }
        return builder.build();
    }

    /**
     * Bedrock embeddings: Titan ({@code amazon.titan-embed-*}) or Cohere ({@code cohere.embed-*}) via
     * {@code langchain4j-bedrock}, with the same explicit access-key credentials (JSON secret) and
     * region resolution as Bedrock chat ({@code params.region} wins over the secret's own region).
     */
    private static EmbeddingModel bedrockEmbedding(ModelConfig modelConfig, String decryptedApiKey) {
        JsonNode node;
        try {
            node = new ObjectMapper().readTree(decryptedApiKey == null ? "" : decryptedApiKey);
        } catch (Exception e) {
            throw new IllegalArgumentException("BEDROCK credential must be JSON {\"accessKeyId\",\"secretAccessKey\"}");
        }
        String accessKeyId = JsonNodes.asText(node, "accessKeyId", null);
        String secret = JsonNodes.asText(node, "secretAccessKey", null);
        if (accessKeyId == null || secret == null) {
            throw new IllegalArgumentException("BEDROCK credential must set accessKeyId and secretAccessKey");
        }
        Region region = Region.of(
                JsonNodes.asText(modelConfig.params(), "region", JsonNodes.asText(node, "region", "us-east-1")));
        StaticCredentialsProvider credentials =
                StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(accessKeyId, secret));
        String model = modelConfig.modelName();
        if (model.contains("cohere.embed")) {
            return BedrockCohereEmbeddingModel.builder()
                    .model(model).region(region).credentialsProvider(credentials).build();
        }
        return BedrockTitanEmbeddingModel.builder()
                .model(model).region(region).credentialsProvider(credentials).build();
    }

    private static String blankToPlaceholder(String decryptedApiKey) {
        return decryptedApiKey == null || decryptedApiKey.isBlank() ? OLLAMA_PLACEHOLDER_API_KEY : decryptedApiKey;
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String requireBaseUrl(ModelConfig modelConfig) {
        String baseUrl = JsonNodes.asText(modelConfig.params(), "baseUrl", null);
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException(
                    modelConfig.provider() + " model config requires a non-blank params.baseUrl to use for embeddings");
        }
        return baseUrl;
    }

    private static UnsupportedOperationException unsupportedProvider(String provider, String reason) {
        return new UnsupportedOperationException(
                "TODO: " + provider + " embedding model is not wired up yet — " + reason + ".");
    }
}
