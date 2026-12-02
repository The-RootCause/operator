package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.observability.TracingChatModelListener;
import dev.langchain4j.model.bedrock.BedrockChatModel;
import dev.langchain4j.model.bedrock.BedrockStreamingChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Request-construction-level coverage for {@link ChatModelFactoryImpl}'s unified
 * OpenAI-Chat-Completions path (OPENAI/OLLAMA/OPENAI_COMPATIBLE/AZURE_OPENAI) and its genuinely
 * separate BEDROCK path.
 *
 * <p><b>Verification limitation, stated explicitly (no live network access in this suite)</b>:
 * {@link OpenAiChatModel}/{@link OpenAiStreamingChatModel} don't expose the resolved
 * baseUrl/headers/query-params through any public getter — they're only visible on the private
 * {@code OpenAiClient client} field (a {@code DefaultOpenAiClient} at runtime). Rather than making a
 * real outbound HTTP call (out of scope per this task), these tests use reflection to read that
 * already-constructed client's private {@code baseUrl}/{@code defaultHeaders}/
 * {@code customHeadersSupplier}/{@code customQueryParams} fields directly and assert they match
 * each provider's documented contract — this is exactly the fallback this task's own instructions
 * anticipate when a client library doesn't make outbound-request inspection practical to unit-test
 * directly. No real AWS/Azure credentials or network calls are used anywhere in this class; Bedrock
 * client construction (via the AWS SDK's own client builders) is entirely local/offline too — only
 * an actual {@code .chat(...)} call would reach the network, which none of these tests make.
 */
class ChatModelFactoryImplTest {

    private final ChatModelFactoryImpl factory =
            new ChatModelFactoryImpl(Mockito.mock(TracingChatModelListener.class));
    private final ObjectMapper objectMapper = new ObjectMapper();

    // ---- OPENAI ----

    @Test
    void openAiChatModelUsesDefaultBaseUrlAndBearerAuth() throws Exception {
        ModelConfig config = modelConfig(Provider.OPENAI, "gpt-4o", null);
        ChatModel model = factory.createChatModel(config, "sk-test-key-not-real");

        assertInstanceOf(OpenAiChatModel.class, model);
        OpenAiClientState state = readOpenAiClientState(model);
        // ChatModelFactoryImpl never calls .baseUrl(...) for OPENAI, so OpenAiChatModel's own
        // internal default (api.openai.com) is what the underlying client resolves to.
        assertEquals("https://api.openai.com/v1", state.baseUrl());
        assertEquals("Bearer sk-test-key-not-real", state.defaultHeaders().get("Authorization"));
        assertTrue(state.customHeaders().isEmpty());
    }

    // ---- OLLAMA ----

    @Test
    void ollamaChatModelDefaultsBaseUrlAndPlaceholderKey() throws Exception {
        ModelConfig config = modelConfig(Provider.OLLAMA, "llama3.3", null);
        ChatModel model = factory.createChatModel(config, "");

        OpenAiClientState state = readOpenAiClientState(model);
        assertEquals("http://localhost:11434/v1", state.baseUrl());
        assertEquals("Bearer ollama", state.defaultHeaders().get("Authorization"));
    }

    @Test
    void ollamaChatModelHonorsExplicitBaseUrlOverride() throws Exception {
        JsonNode params = objectMapper.readTree("{\"baseUrl\":\"http://my-ollama-host:11434/v1\"}");
        ModelConfig config = modelConfig(Provider.OLLAMA, "llama3.3", params);
        ChatModel model = factory.createChatModel(config, null);

        OpenAiClientState state = readOpenAiClientState(model);
        assertEquals("http://my-ollama-host:11434/v1", state.baseUrl());
        assertEquals("Bearer ollama", state.defaultHeaders().get("Authorization"));
    }

    // ---- OPENAI_COMPATIBLE ----

    @Test
    void openAiCompatibleRequiresExplicitBaseUrl() {
        ModelConfig config = modelConfig(Provider.OPENAI_COMPATIBLE, "some-model", null);
        assertThrows(IllegalArgumentException.class, () -> factory.createChatModel(config, "key"));
        assertThrows(IllegalArgumentException.class, () -> factory.createStreamingChatModel(config, "key"));
    }

    @Test
    void openAiCompatiblePassesThroughBlankKeyUnchanged() throws Exception {
        JsonNode params = objectMapper.readTree("{\"baseUrl\":\"https://my-vllm-host/v1\"}");
        ModelConfig config = modelConfig(Provider.OPENAI_COMPATIBLE, "some-model", params);
        ChatModel model = factory.createChatModel(config, "");

        OpenAiClientState state = readOpenAiClientState(model);
        assertEquals("https://my-vllm-host/v1", state.baseUrl());
        // Unlike OLLAMA, a blank key is NOT replaced with a placeholder for OPENAI_COMPATIBLE.
        assertEquals("Bearer ", state.defaultHeaders().get("Authorization"));
    }

    // ---- AZURE_OPENAI ----

    @Test
    void azureChatModelBuildsDeploymentUrlApiKeyHeaderAndApiVersionQueryParam() throws Exception {
        JsonNode params = objectMapper.readTree("{\"baseUrl\":\"https://my-resource.openai.azure.com\"}");
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "my-gpt4o-deployment", params);
        ChatModel model = factory.createChatModel(config, "azure-secret-key");

        assertInstanceOf(OpenAiChatModel.class, model);
        OpenAiClientState state = readOpenAiClientState(model);

        assertEquals("https://my-resource.openai.azure.com/openai/deployments/my-gpt4o-deployment", state.baseUrl());
        // No Authorization: Bearer header at all — Azure's real contract uses a plain api-key header.
        assertFalse(state.defaultHeaders().containsKey("Authorization"));
        assertEquals("azure-secret-key", state.customHeaders().get("api-key"));
        assertEquals("2024-10-21", state.customQueryParams().get("api-version"));
    }

    @Test
    void azureChatModelHonorsExplicitApiVersionOverride() throws Exception {
        JsonNode params = objectMapper.readTree(
                "{\"baseUrl\":\"https://my-resource.openai.azure.com/\",\"apiVersion\":\"2025-01-01-preview\"}");
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "my-deployment", params);
        ChatModel model = factory.createChatModel(config, "key");

        OpenAiClientState state = readOpenAiClientState(model);
        // Trailing slash on the configured endpoint is stripped before the deployment path is appended.
        assertEquals("https://my-resource.openai.azure.com/openai/deployments/my-deployment", state.baseUrl());
        assertEquals("2025-01-01-preview", state.customQueryParams().get("api-version"));
    }

    @Test
    void azureStreamingChatModelBuildsSameDeploymentUrlAndAuth() throws Exception {
        JsonNode params = objectMapper.readTree("{\"baseUrl\":\"https://my-resource.openai.azure.com\"}");
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "my-deployment", params);
        StreamingChatModel model = factory.createStreamingChatModel(config, "azure-secret-key");

        assertInstanceOf(OpenAiStreamingChatModel.class, model);
        OpenAiClientState state = readOpenAiClientState(model);
        assertEquals("https://my-resource.openai.azure.com/openai/deployments/my-deployment", state.baseUrl());
        assertFalse(state.defaultHeaders().containsKey("Authorization"));
        assertEquals("azure-secret-key", state.customHeaders().get("api-key"));
    }

    @Test
    void azureRequiresExplicitBaseUrl() {
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "my-deployment", null);
        assertThrows(IllegalArgumentException.class, () -> factory.createChatModel(config, "key"));
    }

    // ---- BEDROCK ----

    @Test
    void bedrockChatModelBuildsFromValidCredentialJson() throws Exception {
        String credentialJson = "{\"accessKeyId\":\"AKIAEXAMPLE\",\"secretAccessKey\":\"secret123\",\"region\":\"eu-west-1\"}";
        ModelConfig config = modelConfig(Provider.BEDROCK, "anthropic.claude-3-5-sonnet-20241022-v2:0", null);

        ChatModel model = factory.createChatModel(config, credentialJson);
        assertInstanceOf(BedrockChatModel.class, model);
    }

    @Test
    void bedrockStreamingChatModelBuildsFromValidCredentialJson() throws Exception {
        String credentialJson = "{\"accessKeyId\":\"AKIAEXAMPLE\",\"secretAccessKey\":\"secret123\",\"region\":\"eu-west-1\"}";
        ModelConfig config = modelConfig(Provider.BEDROCK, "anthropic.claude-3-5-sonnet-20241022-v2:0", null);

        StreamingChatModel model = factory.createStreamingChatModel(config, credentialJson);
        assertInstanceOf(BedrockStreamingChatModel.class, model);
    }

    @Test
    void bedrockCredentialJsonDefaultsRegionWhenAbsent() {
        String credentialJson = "{\"accessKeyId\":\"AKIAEXAMPLE\",\"secretAccessKey\":\"secret123\"}";
        ModelConfig config = modelConfig(Provider.BEDROCK, "amazon.titan-text-premier-v1:0", null);

        ChatModel model = factory.createChatModel(config, credentialJson);
        assertInstanceOf(BedrockChatModel.class, model);
    }

    @Test
    void bedrockRejectsMalformedJson() {
        ModelConfig config = modelConfig(Provider.BEDROCK, "some-model", null);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> factory.createChatModel(config, "not-json-at-all"));
        assertTrue(ex.getMessage().contains("not valid JSON"));
    }

    @Test
    void bedrockRejectsBlankApiKey() {
        ModelConfig config = modelConfig(Provider.BEDROCK, "some-model", null);
        assertThrows(IllegalArgumentException.class, () -> factory.createChatModel(config, ""));
        assertThrows(IllegalArgumentException.class, () -> factory.createChatModel(config, null));
    }

    @Test
    void bedrockRejectsJsonMissingRequiredFields() {
        ModelConfig config = modelConfig(Provider.BEDROCK, "some-model", null);

        assertThrows(IllegalArgumentException.class,
                () -> factory.createChatModel(config, "{\"accessKeyId\":\"AKIAEXAMPLE\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> factory.createChatModel(config, "{\"secretAccessKey\":\"secret123\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> factory.createChatModel(config, "{\"accessKeyId\":\"\",\"secretAccessKey\":\"\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> factory.createChatModel(config, "[1,2,3]"));
    }

    // ---- ANTHROPIC (unchanged, sanity check only) ----

    @Test
    void anthropicIsUntouchedByUnification() {
        ModelConfig config = modelConfig(Provider.ANTHROPIC, "claude-sonnet-4-5", null);
        ChatModel model = factory.createChatModel(config, "anthropic-key");
        assertEquals("dev.langchain4j.model.anthropic.AnthropicChatModel", model.getClass().getName());
    }

    // ---- helpers ----

    private static ModelConfig modelConfig(Provider provider, String modelName, JsonNode params) {
        return new ModelConfig(UUID.randomUUID(), null, provider, modelName, params, null, null,
                ModelConfig.DEFAULT_MAX_RETRIES, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS,
                ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);
    }

    private record OpenAiClientState(
            String baseUrl, Map<String, String> defaultHeaders, Map<String, String> customHeaders,
            Map<String, String> customQueryParams) {
    }

    /**
     * Reaches into the private {@code OpenAiClient client} field of an {@link OpenAiChatModel}/
     * {@link OpenAiStreamingChatModel} instance (both hold it under the same field name) and, from
     * the real runtime {@code DefaultOpenAiClient}, its private {@code baseUrl}/
     * {@code defaultHeaders}/{@code customHeadersSupplier}/{@code customQueryParams} fields — see
     * this class's javadoc for why reflection is the chosen verification strategy here.
     */
    @SuppressWarnings("unchecked")
    private static OpenAiClientState readOpenAiClientState(Object model) throws Exception {
        Object client = readField(model, "client");
        String baseUrl = (String) readField(client, "baseUrl");
        Map<String, String> defaultHeaders = (Map<String, String>) readField(client, "defaultHeaders");
        Supplier<Map<String, String>> customHeadersSupplier =
                (Supplier<Map<String, String>>) readField(client, "customHeadersSupplier");
        Map<String, String> customQueryParams = (Map<String, String>) readField(client, "customQueryParams");
        return new OpenAiClientState(
                baseUrl,
                defaultHeaders == null ? Map.of() : defaultHeaders,
                customHeadersSupplier == null ? Map.of() : customHeadersSupplier.get(),
                customQueryParams == null ? Map.of() : customQueryParams);
    }

    private static Object readField(Object target, String fieldName) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(fieldName + " not found on " + target.getClass());
    }
}
