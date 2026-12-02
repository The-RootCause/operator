package com.platform.langchain4j.cache;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Provider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PromptCacheRequestRewriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String OPENAI_BODY = """
            {"model":"m","messages":[{"role":"system","content":"You are a helpful agent."},\
            {"role":"user","content":"hi"},{"role":"assistant","content":"hello"},\
            {"role":"user","content":"what time is it?"}],"temperature":0.7,"stream":true}""";

    private static final String ANTHROPIC_BODY = """
            {"model":"m","messages":[{"role":"user","content":[{"type":"text","text":"hi"}]}],\
            "system":[{"type":"text","text":"Be brief.","cache_control":{"type":"ephemeral"}}],\
            "max_tokens":512,"stream":true,\
            "tools":[{"name":"a","input_schema":{}},{"name":"b","input_schema":{},"cache_control":{"type":"ephemeral"}}]}""";

    private static PromptCacheRequestRewriter rewriter(boolean enabled, PromptCacheConfig.Ttl ttl, PromptCacheConfig.Mode mode) {
        return new PromptCacheRequestRewriter(new PromptCacheConfig(enabled, ttl), mode);
    }

    @Test
    void offReturnsTheExactSameBytes() {
        for (PromptCacheConfig.Mode mode : PromptCacheConfig.Mode.values()) {
            assertThat(rewriter(false, PromptCacheConfig.Ttl.ONE_HOUR, mode).rewrite(OPENAI_BODY)).isSameAs(OPENAI_BODY);
            assertThat(rewriter(false, PromptCacheConfig.Ttl.ONE_HOUR, mode).rewrite(ANTHROPIC_BODY)).isSameAs(ANTHROPIC_BODY);
        }
    }

    @Test
    void automaticAndUnsupportedModesNeverTouchTheBody() {
        assertThat(rewriter(true, null, PromptCacheConfig.Mode.PROVIDER_AUTOMATIC).rewrite(OPENAI_BODY)).isSameAs(OPENAI_BODY);
        assertThat(rewriter(true, null, PromptCacheConfig.Mode.NONE).rewrite(OPENAI_BODY)).isSameAs(OPENAI_BODY);
    }

    @Test
    void nonJsonOrMessagelessBodiesPassThrough() {
        PromptCacheRequestRewriter on = rewriter(true, null, PromptCacheConfig.Mode.OPENAI_COMPATIBLE_BLOCKS);
        assertThat(on.rewrite("not json")).isEqualTo("not json");
        assertThat(on.rewrite("{\"input\":\"embed me\"}")).isEqualTo("{\"input\":\"embed me\"}");
        assertThat(on.rewrite(null)).isNull();
    }

    @Test
    void openAiCompatibleMarksTheSystemPrefixAndTheLatestUserMessage() throws Exception {
        String out = rewriter(true, PromptCacheConfig.Ttl.FIVE_MINUTES, PromptCacheConfig.Mode.OPENAI_COMPATIBLE_BLOCKS)
                .rewrite(OPENAI_BODY);
        JsonNode messages = MAPPER.readTree(out).get("messages");

        JsonNode system = messages.get(0).get("content");
        assertThat(system.isArray()).isTrue();
        assertThat(system.get(0).get("text").asText()).isEqualTo("You are a helpful agent.");
        assertThat(system.get(0).get("cache_control").toString()).isEqualTo("{\"type\":\"ephemeral\"}");
        // History in between is untouched.
        assertThat(messages.get(1).get("content").asText()).isEqualTo("hi");
        assertThat(messages.get(2).get("content").asText()).isEqualTo("hello");
        assertThat(messages.get(3).get("content").get(0).get("cache_control")).isNotNull();
        // Other fields and their order survive.
        assertThat(out).startsWith("{\"model\":\"m\",\"messages\":").endsWith(",\"temperature\":0.7,\"stream\":true}");
        assertThat(out.split("cache_control", -1)).hasSize(3);
    }

    @Test
    void openAiCompatibleOneHourTtl() throws Exception {
        String out = rewriter(true, PromptCacheConfig.Ttl.ONE_HOUR, PromptCacheConfig.Mode.OPENAI_COMPATIBLE_BLOCKS)
                .rewrite(OPENAI_BODY);
        JsonNode marker = MAPPER.readTree(out).get("messages").get(0).get("content").get(0).get("cache_control");
        assertThat(marker.toString()).isEqualTo("{\"type\":\"ephemeral\",\"ttl\":\"1h\"}");
    }

    @Test
    void rewriteIsDeterministic() {
        PromptCacheRequestRewriter on = rewriter(true, PromptCacheConfig.Ttl.ONE_HOUR, PromptCacheConfig.Mode.OPENAI_COMPATIBLE_BLOCKS);
        assertThat(on.rewrite(OPENAI_BODY)).isEqualTo(on.rewrite(OPENAI_BODY));
    }

    @Test
    void anthropicAddsAutomaticCachingAndKeepsTheNativeMarkers() throws Exception {
        JsonNode out = MAPPER.readTree(rewriter(true, PromptCacheConfig.Ttl.FIVE_MINUTES, PromptCacheConfig.Mode.ANTHROPIC)
                .rewrite(ANTHROPIC_BODY));
        assertThat(out.get("cache_control").toString()).isEqualTo("{\"type\":\"ephemeral\"}");
        assertThat(out.get("system").get(0).get("cache_control").toString()).isEqualTo("{\"type\":\"ephemeral\"}");
        assertThat(out.get("tools").get(1).get("cache_control").toString()).isEqualTo("{\"type\":\"ephemeral\"}");
    }

    @Test
    void anthropicOneHourTtlIsSetOnEveryBreakpoint() throws Exception {
        String out = rewriter(true, PromptCacheConfig.Ttl.ONE_HOUR, PromptCacheConfig.Mode.ANTHROPIC).rewrite(ANTHROPIC_BODY);
        JsonNode node = MAPPER.readTree(out);
        String oneHour = "{\"type\":\"ephemeral\",\"ttl\":\"1h\"}";
        assertThat(node.get("cache_control").toString()).isEqualTo(oneHour);
        assertThat(node.get("system").get(0).get("cache_control").toString()).isEqualTo(oneHour);
        assertThat(node.get("tools").get(1).get("cache_control").toString()).isEqualTo(oneHour);
        // At most 4 breakpoints per request.
        assertThat(out.split("cache_control", -1).length - 1).isLessThanOrEqualTo(4);
    }

    @Test
    void configReadsParamsAndDefaults() throws Exception {
        assertThat(PromptCacheConfig.fromParams(null)).isEqualTo(PromptCacheConfig.OFF);
        assertThat(PromptCacheConfig.fromParams(MAPPER.readTree("{\"maxTokens\":10}")).enabled()).isFalse();
        assertThat(PromptCacheConfig.fromParams(MAPPER.readTree("{\"promptCache\":{\"enabled\":false,\"ttl\":\"1h\"}}")).enabled()).isFalse();
        PromptCacheConfig on = PromptCacheConfig.fromParams(MAPPER.readTree("{\"promptCache\":{\"enabled\":true}}"));
        assertThat(on.enabled()).isTrue();
        assertThat(on.ttl()).isEqualTo(PromptCacheConfig.Ttl.FIVE_MINUTES);
        assertThat(PromptCacheConfig.fromParams(MAPPER.readTree("{\"promptCache\":{\"enabled\":true,\"ttl\":\"1H\"}}")).ttl())
                .isEqualTo(PromptCacheConfig.Ttl.ONE_HOUR);
        assertThat(on.rewritesRequests(Provider.ANTHROPIC)).isTrue();
        assertThat(on.rewritesRequests(Provider.OPENAI_COMPATIBLE)).isTrue();
        assertThat(on.rewritesRequests(Provider.OPENAI)).isFalse();
        assertThat(on.rewritesRequests(Provider.OLLAMA)).isFalse();
    }
}
