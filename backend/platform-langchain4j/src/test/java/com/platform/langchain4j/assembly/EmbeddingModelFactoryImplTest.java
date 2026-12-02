package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Companion to {@link ChatModelFactoryImplTest}: confirms {@link EmbeddingModelFactoryImpl}'s
 * {@code AZURE_OPENAI} branch — unified onto {@link OpenAiEmbeddingModel} the same way
 * {@link ChatModelFactoryImpl} unified its chat-model branch — builds the same real Azure
 * deployment-path URL and {@code api-key} header contract. See {@link ChatModelFactoryImplTest}'s
 * class javadoc for why reflection is used here (no public getter exposes the resolved
 * baseUrl/headers) and the live-testing limitation.
 */
class EmbeddingModelFactoryImplTest {

    private final EmbeddingModelFactoryImpl factory = new EmbeddingModelFactoryImpl();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void azureEmbeddingModelBuildsDeploymentUrlAndApiKeyHeader() throws Exception {
        JsonNode params = objectMapper.readTree("{\"baseUrl\":\"https://my-resource.openai.azure.com\"}");
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "text-embedding-3-small-deployment", params);

        EmbeddingModel model = factory.createEmbeddingModel(config, "azure-secret-key");
        assertInstanceOf(OpenAiEmbeddingModel.class, model);

        OpenAiEmbeddingClientState state = readClientState(model);
        assertEquals(
                "https://my-resource.openai.azure.com/openai/deployments/text-embedding-3-small-deployment",
                state.baseUrl());
        assertFalse(state.defaultHeaders().containsKey("Authorization"));
        assertEquals("azure-secret-key", state.customHeaders().get("api-key"));
        assertEquals("2024-10-21", state.customQueryParams().get("api-version"));
    }

    @Test
    void azureEmbeddingModelRequiresExplicitBaseUrl() {
        ModelConfig config = modelConfig(Provider.AZURE_OPENAI, "some-deployment", null);
        assertThrows(IllegalArgumentException.class, () -> factory.createEmbeddingModel(config, "key"));
    }

    @Test
    void openAiEmbeddingModelStillUsesBearerAuth() throws Exception {
        ModelConfig config = modelConfig(Provider.OPENAI, "text-embedding-3-small", null);
        EmbeddingModel model = factory.createEmbeddingModel(config, "sk-test-key-not-real");

        OpenAiEmbeddingClientState state = readClientState(model);
        assertEquals("Bearer sk-test-key-not-real", state.defaultHeaders().get("Authorization"));
    }

    private static ModelConfig modelConfig(Provider provider, String modelName, JsonNode params) {
        return new ModelConfig(UUID.randomUUID(), null, provider, modelName, params, null, null,
                ModelConfig.DEFAULT_MAX_RETRIES, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS,
                ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);
    }

    private record OpenAiEmbeddingClientState(
            String baseUrl, Map<String, String> defaultHeaders, Map<String, String> customHeaders,
            Map<String, String> customQueryParams) {
    }

    @SuppressWarnings("unchecked")
    private static OpenAiEmbeddingClientState readClientState(Object model) throws Exception {
        Object client = readField(model, "client");
        String baseUrl = (String) readField(client, "baseUrl");
        Map<String, String> defaultHeaders = (Map<String, String>) readField(client, "defaultHeaders");
        Supplier<Map<String, String>> customHeadersSupplier =
                (Supplier<Map<String, String>>) readField(client, "customHeadersSupplier");
        Map<String, String> customQueryParams = (Map<String, String>) readField(client, "customQueryParams");
        return new OpenAiEmbeddingClientState(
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
