package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import dev.langchain4j.model.bedrock.BedrockCachePointPlacement;
import dev.langchain4j.model.bedrock.BedrockChatModel;
import dev.langchain4j.model.bedrock.BedrockChatRequestParameters;
import dev.langchain4j.model.bedrock.BedrockStreamingChatModel;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.bedrockruntime.model.CacheTTL;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Bedrock prompt caching goes through LangChain4j's native Converse cache points. */
class BedrockPromptCacheTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CREDENTIALS =
            "{\"accessKeyId\":\"AKIAEXAMPLEEXAMPLE\",\"secretAccessKey\":\"not-a-real-secret\",\"region\":\"eu-west-1\"}";
    private static final String CLAUDE = "anthropic.claude-3-5-sonnet-20241022-v2:0";
    private final ChatModelFactoryImpl factory = new ChatModelFactoryImpl(null);

    private static ModelConfig config(String modelId, String promptCacheJson) throws Exception {
        JsonNode params = promptCacheJson == null ? null
                : MAPPER.readTree("{\"promptCache\":" + promptCacheJson + "}");
        return new ModelConfig(UUID.randomUUID(), null, Provider.BEDROCK, modelId, params, null, null, 1, 10, 2.0);
    }

    private BedrockChatRequestParameters streamingDefaults(ModelConfig config) {
        return ((BedrockStreamingChatModel) factory.createStreamingChatModel(config, CREDENTIALS)).defaultRequestParameters();
    }

    @Test
    void offLeavesTheRequestParametersAsBefore() throws Exception {
        BedrockChatRequestParameters without = streamingDefaults(config(CLAUDE, null));
        BedrockChatRequestParameters disabled = streamingDefaults(config(CLAUDE, "{\"enabled\":false,\"ttl\":\"1h\"}"));
        assertThat(without.cachePointPlacement()).isNull();
        assertThat(disabled.cachePointPlacement()).isNull();
        assertThat(disabled).isEqualTo(without);
    }

    @Test
    void claudeGetsACachePointAfterTheSystemPrompt() throws Exception {
        BedrockChatRequestParameters fiveMinutes = streamingDefaults(config(CLAUDE, "{\"enabled\":true,\"ttl\":\"5m\"}"));
        assertThat(fiveMinutes.cachePointPlacement()).isEqualTo(BedrockCachePointPlacement.AFTER_SYSTEM);
        assertThat(fiveMinutes.cacheTtl()).isNull();

        BedrockChatRequestParameters oneHour = streamingDefaults(config("us." + CLAUDE, "{\"enabled\":true,\"ttl\":\"1h\"}"));
        assertThat(oneHour.cachePointPlacement()).isEqualTo(BedrockCachePointPlacement.AFTER_SYSTEM);
        assertThat(oneHour.cacheTtl()).isEqualTo(CacheTTL.VALUE_1_H);

        BedrockChatModel blocking = (BedrockChatModel) factory.createChatModel(config(CLAUDE, "{\"enabled\":true}"), CREDENTIALS);
        assertThat(blocking.defaultRequestParameters().cachePointPlacement()).isEqualTo(BedrockCachePointPlacement.AFTER_SYSTEM);
    }

    @Test
    void novaCachesWithTheDefaultTtlOnly() throws Exception {
        BedrockChatRequestParameters nova = streamingDefaults(config("amazon.nova-pro-v1:0", "{\"enabled\":true,\"ttl\":\"1h\"}"));
        assertThat(nova.cachePointPlacement()).isEqualTo(BedrockCachePointPlacement.AFTER_SYSTEM);
        assertThat(nova.cacheTtl()).isNull();
    }

    @Test
    void modelsWithoutCachePointSupportAreLeftAlone() throws Exception {
        BedrockChatRequestParameters titan = streamingDefaults(config("amazon.titan-text-premier-v1:0", "{\"enabled\":true}"));
        assertThat(titan.cachePointPlacement()).isNull();
        assertThat(ChatModelFactoryImpl.supportsBedrockCachePoints("meta.llama3-70b-instruct-v1:0")).isFalse();
        assertThat(ChatModelFactoryImpl.supportsBedrockCachePoints("eu.amazon.nova-lite-v1:0")).isTrue();
    }
}
