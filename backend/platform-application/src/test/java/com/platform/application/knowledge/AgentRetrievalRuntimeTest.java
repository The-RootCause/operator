package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.modelconfig.UtilityChatModelService;
import com.platform.domain.Agent;
import com.platform.domain.integration.RetrievalSettings;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.RetrievalRuntimeOptions;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Agent-level {@code runtime.retrieval} (docs/retrieval.md "Agent runtime options"): precedence
 * agent grant override &gt; agent runtime &gt; KB, and the query rewrite plugged into the assembly with
 * fail-open behaviour.
 */
class AgentRetrievalRuntimeTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID kbLlm = UUID.randomUUID();
    private final UUID agentLlm = UUID.randomUUID();
    private final UUID connection = UUID.randomUUID();

    private JsonNode json(String raw) throws Exception {
        return mapper.readTree(raw);
    }

    private RetrievalSettings resolve(JsonNode kb, RetrievalRuntimeOptions runtime, JsonNode grant) {
        JsonNode effectiveKb = runtime == null ? kb : RetrievalSettingsResolver.withAgentRuntime(kb,
                runtime.minRelevance(), runtime.weakHitThreshold(), runtime.llmRerankModelConfigId());
        return RetrievalSettingsResolver.resolve(effectiveKb, null, grant);
    }

    @Test
    void agentRuntimeBeatsTheKb_andTheGrantBeatsTheAgentRuntime() throws Exception {
        JsonNode kb = json("{\"minRelevance\":0.2,\"weakHitThreshold\":0.4,\"llmRerankModelConfigId\":\"" + kbLlm + "\"}");
        RetrievalRuntimeOptions runtime = new RetrievalRuntimeOptions(null, 0.35, 0.6, agentLlm);

        RetrievalSettings kbOnly = resolve(kb, null, null);
        assertThat(kbOnly.minRelevance()).isEqualTo(0.2);
        assertThat(kbOnly.weakHitThreshold()).isEqualTo(0.4);
        assertThat(kbOnly.llmRerankModelConfigId()).isEqualTo(kbLlm);

        RetrievalSettings withAgent = resolve(kb, runtime, null);
        assertThat(withAgent.minRelevance()).isEqualTo(0.35);
        assertThat(withAgent.weakHitThreshold()).isEqualTo(0.6);
        assertThat(withAgent.llmRerankModelConfigId()).isEqualTo(agentLlm);

        RetrievalSettings withGrant = resolve(kb, runtime, json("{\"minRelevance\":0.5,\"weakHitThreshold\":0.7}"));
        assertThat(withGrant.minRelevance()).isEqualTo(0.5);
        assertThat(withGrant.weakHitThreshold()).isEqualTo(0.7);
        assertThat(withGrant.llmRerankModelConfigId()).isEqualTo(agentLlm);

        // A grant re-ranker choice still wins over the agent's LLM re-ranker.
        assertThat(resolve(kb, runtime, json("{\"rerankerId\":\"none\"}")).llmRerankModelConfigId()).isNull();
        RetrievalSettings grantConnection = resolve(kb, runtime, json("{\"rerankerId\":\"" + connection + "\"}"));
        assertThat(grantConnection.rerankerId()).isEqualTo(connection);
        assertThat(grantConnection.llmRerankModelConfigId()).isNull();
    }

    @Test
    void agentLlmRerankerReplacesAKbConnectionReranker_andEmptyRuntimeChangesNothing() throws Exception {
        JsonNode kb = json("{\"rerankerId\":\"" + connection + "\",\"rerankCandidates\":60}");
        RetrievalSettings withAgent = resolve(kb, new RetrievalRuntimeOptions(null, null, null, agentLlm), null);
        assertThat(withAgent.rerankerId()).isNull();
        assertThat(withAgent.llmRerankModelConfigId()).isEqualTo(agentLlm);
        assertThat(withAgent.rerankCandidates()).isEqualTo(RetrievalSettings.DEFAULT_LLM_RERANK_CANDIDATES);

        assertThat(RetrievalSettingsResolver.withAgentRuntime(kb, null, null, null)).isSameAs(kb);
        assertThat(resolve(kb, new RetrievalRuntimeOptions(null, null, null, null), null))
                .isEqualTo(resolve(kb, null, null));
    }

    @Test
    void runtimeRetrievalParsesCanonicallyAndRejectsBadValues() throws Exception {
        AgentRuntimeOptions options = AgentRuntimeOptions.parse(json("{\"retrieval\":{\"weakHitThreshold\":0.5,"
                + "\"queryTransform\":{\"enabled\":true,\"historyTurns\":4},\"llmRerankModelConfigId\":\"" + agentLlm + "\"}}"));
        assertThat(options.retrieval().queryTransformEnabled()).isTrue();
        assertThat(options.retrieval().queryTransform().historyTurns()).isEqualTo(4);
        assertThat(options.toJson().toString()).isEqualTo("{\"retrieval\":{\"llmRerankModelConfigId\":\"" + agentLlm
                + "\",\"queryTransform\":{\"enabled\":true,\"historyTurns\":4},\"weakHitThreshold\":0.5}}");
        assertThat(AgentRuntimeOptions.canonicalize(json("{\"retrieval\":{}}"))).isNull();

        assertRejected("{\"retrieval\":{\"minRelevance\":1.5}}", "retrieval.minRelevance");
        assertRejected("{\"retrieval\":{\"queryTransform\":{\"enabled\":true,\"historyTurns\":50}}}",
                "retrieval.queryTransform.historyTurns");
        assertRejected("{\"retrieval\":{\"queryTransform\":{\"enabled\":true,\"modelConfig\":\"nope\"}}}",
                "retrieval.queryTransform.modelConfig");
        assertRejected("{\"retrieval\":{\"topK\":3}}", "retrieval.topK");
    }

    @Test
    void runtimeRoutingHopCapFallbackParsesAndValidates() throws Exception {
        AgentRuntimeOptions options = AgentRuntimeOptions.parse(json("{\"routing\":{\"hopCapFallbackMessage\":\"Try again.\"}}"));
        assertThat(options.hopCapFallbackMessage()).isEqualTo("Try again.");
        assertThat(AgentRuntimeOptions.canonicalize(json("{\"routing\":{}}"))).isNull();
        assertRejected("{\"routing\":{\"hopCapFallbackMessage\":\" \"}}", "routing.hopCapFallbackMessage");
        assertRejected("{\"routing\":{\"hopCapFallbackMessage\":\"" + "x".repeat(2001) + "\"}}",
                "routing.hopCapFallbackMessage");
        assertRejected("{\"routing\":{\"maxHops\":3}}", "routing.maxHops");
    }

    private void assertRejected(String raw, String path) throws Exception {
        try {
            AgentRuntimeOptions.parse(json(raw));
            throw new AssertionError("expected a rejection at " + path);
        } catch (com.platform.langchain4j.runtime.RuntimeOptionsException e) {
            assertThat(e.path()).isEqualTo(path);
        }
    }

    // ------------------------------------------------------------------ query rewrite wiring

    private static AssemblyRequest request() {
        Agent agent = mock(Agent.class);
        when(agent.environmentId()).thenReturn(UUID.randomUUID());
        when(agent.slug()).thenReturn("support");
        return new AssemblyRequest(agent, null, "", java.util.List.of(), java.util.List.of(), Map.of(), null, null,
                java.util.List.of(), null, null, null, Map.of(), Map.of(), null, null);
    }

    private static ChatModel model() {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(dev.langchain4j.data.message.AiMessage.from("rewritten")).build();
            }
        };
    }

    @Test
    void queryTransformIsPluggedWhenEnabled_usingTheUtilityModelByDefault() {
        UtilityChatModelService models = mock(UtilityChatModelService.class);
        when(models.utilityChatModel(any())).thenReturn(Optional.of(
                new UtilityChatModelService.ResolvedChatModel(UUID.randomUUID(), "small", model())));
        QueryTransformService transforms = new QueryTransformService(models);
        RetrievalRuntimeOptions on = new RetrievalRuntimeOptions(
                new RetrievalRuntimeOptions.QueryTransform(true, null, 2), null, null, null);

        AssemblyRequest plugged = com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), on, false, true, transforms);
        assertThat(plugged.queryTransformer())
                .isInstanceOf(com.platform.langchain4j.retrieval.ContextualQueryTransformer.class);

        // Off, direct-tool, or no knowledge base: the default (compressing) transformer stays.
        RetrievalRuntimeOptions off = new RetrievalRuntimeOptions(
                new RetrievalRuntimeOptions.QueryTransform(false, null, null), null, null, null);
        assertThat(com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), off, false, true, transforms).queryTransformer()).isNull();
        assertThat(com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), on, true, true, transforms).queryTransformer()).isNull();
        assertThat(com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), on, false, false, transforms).queryTransformer()).isNull();
    }

    @Test
    void queryTransformFailsOpenWhenNoModelIsUsableOrResolutionThrows() {
        UtilityChatModelService models = mock(UtilityChatModelService.class);
        UUID named = UUID.randomUUID();
        when(models.chatModel(named, null)).thenReturn(Optional.empty());
        when(models.utilityChatModel(any())).thenReturn(Optional.empty());
        RetrievalRuntimeOptions on = new RetrievalRuntimeOptions(
                new RetrievalRuntimeOptions.QueryTransform(true, named, null), null, null, null);
        assertThat(com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), on, false, true, new QueryTransformService(models)).queryTransformer())
                .isNull();

        QueryTransformService broken = mock(QueryTransformService.class);
        when(broken.contextualRewriter(any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        assertThat(com.platform.application.chat.TurnContextAssemblerTestAccess
                .withAgentQueryTransform(request(), on, false, true, broken).queryTransformer()).isNull();
    }
}
