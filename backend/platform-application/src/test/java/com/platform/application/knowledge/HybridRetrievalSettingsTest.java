package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.integration.RetrievalSettings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** docs/retrieval.md settings: mode, minRelevance (+ agent-grant override precedence), LLM re-ranker, keywordLanguage. */
class HybridRetrievalSettingsTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID reranker = UUID.randomUUID();
    private final UUID chatModel = UUID.randomUUID();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    @Test
    void noNewSettingsMeansVectorModeNoFloorNoLlmReranker() {
        RetrievalSettings s = RetrievalSettingsResolver.resolve(null, null, null);
        assertThat(s.mode()).isEqualTo("vector");
        assertThat(s.hybrid()).isFalse();
        assertThat(s.minRelevance()).isNull();
        assertThat(s.llmRerankModelConfigId()).isNull();
        assertThat(s.keywordLanguage()).isEqualTo("simple");
        assertThat(s.reranks()).isFalse();
        assertThat(s).isEqualTo(RetrievalSettings.defaults());
    }

    @Test
    void minRelevance_agentOverrideBeatsKb_kbBeatsNone() throws Exception {
        JsonNode kb = json("{\"mode\":\"hybrid\",\"minRelevance\":0.3}");
        assertThat(RetrievalSettingsResolver.resolve(kb, null, null).minRelevance()).isEqualTo(0.3);
        assertThat(RetrievalSettingsResolver.resolve(kb, null, json("{\"minRelevance\":0.55}")).minRelevance()).isEqualTo(0.55);
        // An override that sets other keys only inherits the KB floor.
        assertThat(RetrievalSettingsResolver.resolve(kb, null, json("{\"topK\":2}")).minRelevance()).isEqualTo(0.3);
        // Override alone works for a KB without a floor.
        assertThat(RetrievalSettingsResolver.resolve(null, null, json("{\"minRelevance\":0.2}")).minRelevance()).isEqualTo(0.2);
        assertThat(RetrievalSettingsResolver.resolve(kb, null, null).hybrid()).isTrue();
    }

    @Test
    void llmReranker_defaultsToASmallerCandidatePool_andOverrideNoneTurnsItOff() throws Exception {
        JsonNode kb = json("{\"llmRerankModelConfigId\":\"" + chatModel + "\",\"rerankKeepTop\":3}");
        RetrievalSettings s = RetrievalSettingsResolver.resolve(kb, null, null);
        assertThat(s.llmRerankModelConfigId()).isEqualTo(chatModel);
        assertThat(s.reranks()).isTrue();
        assertThat(s.rerankCandidates()).isEqualTo(RetrievalSettings.DEFAULT_LLM_RERANK_CANDIDATES);
        assertThat(s.fetchCount()).isEqualTo(20);

        RetrievalSettings off = RetrievalSettingsResolver.resolve(kb, null, json("{\"rerankerId\":\"none\"}"));
        assertThat(off.llmRerankModelConfigId()).isNull();
        assertThat(off.reranks()).isFalse();

        RetrievalSettings swapped = RetrievalSettingsResolver.resolve(kb, null, json("{\"rerankerId\":\"" + reranker + "\"}"));
        assertThat(swapped.rerankerId()).isEqualTo(reranker);
        assertThat(swapped.llmRerankModelConfigId()).isNull();
    }

    @Test
    void normalizeKb_acceptsAndCanonicalisesTheNewKeys() throws Exception {
        ObjectNode out = RetrievalSettingsResolver.normalizeKbRetrieval(
                json("{\"mode\":\"HYBRID\",\"minRelevance\":0.4,\"keywordLanguage\":\"English\",\"llmRerankModelConfigId\":\"" + chatModel + "\"}"),
                id -> false, chatModel::equals);
        assertThat(out.get("mode").asText()).isEqualTo("hybrid");
        assertThat(out.get("minRelevance").asDouble()).isEqualTo(0.4);
        assertThat(out.get("keywordLanguage").asText()).isEqualTo("english");
        assertThat(out.get("llmRerankModelConfigId").asText()).isEqualTo(chatModel.toString());

        // Defaults aren't stored, so an untouched KB stays byte-identical in kb.yaml.
        assertThat(RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"mode\":\"vector\",\"keywordLanguage\":\"simple\"}"),
                id -> false, id -> false)).isNull();
    }

    @Test
    void normalizeKb_rejectsBadValues() throws Exception {
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"mode\":\"bm25\"}"), id -> false, id -> false))
                .hasMessageContaining("retrieval.mode");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"minRelevance\":1.5}"), id -> false, id -> false))
                .hasMessageContaining("minRelevance");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"keywordLanguage\":\"klingon\"}"), id -> false, id -> false))
                .hasMessageContaining("keywordLanguage");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(
                json("{\"llmRerankModelConfigId\":\"" + chatModel + "\"}"), id -> false, id -> false))
                .hasMessageContaining("chat model of this project");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(
                json("{\"rerankerId\":\"" + reranker + "\",\"llmRerankModelConfigId\":\"" + chatModel + "\"}"),
                reranker::equals, chatModel::equals))
                .hasMessageContaining("not both");
    }

    @Test
    void normalizeOverride_acceptsMinRelevanceOnly_inRange() throws Exception {
        assertThat(RetrievalSettingsResolver.normalizeAgentOverride(json("{\"minRelevance\":0.25,\"topK\":3}"), id -> false))
                .isEqualTo(json("{\"topK\":3,\"minRelevance\":0.25}"));
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeAgentOverride(json("{\"minRelevance\":-0.1}"), id -> false))
                .hasMessageContaining("minRelevance");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeAgentOverride(json("{\"mode\":\"hybrid\"}"), id -> false))
                .hasMessageContaining("Unknown retrievalOverride setting");
    }

    @Test
    void kbYamlRoundTripOfTheNewKeys() throws Exception {
        JsonNode db = json("{\"mode\":\"hybrid\",\"minRelevance\":0.35,\"keywordLanguage\":\"german\",\"llmRerankModelConfigId\":\"" + chatModel + "\"}");
        Map<String, Object> yaml = RetrievalSettingsResolver.toYaml(db, id -> null);
        assertThat(yaml).containsEntry("mode", "hybrid").containsEntry("min_relevance", 0.35)
                .containsEntry("keyword_language", "german").containsEntry("llm_rerank_model", chatModel.toString());
        List<String> unresolved = new ArrayList<>();
        assertThat(RetrievalSettingsResolver.fromYaml(yaml, slug -> null, unresolved::add)).isEqualTo(db);
        assertThat(unresolved).isEmpty();
    }

    @Test
    void weakHitThreshold_overrideBeatsKb_defaultHalf_validated() throws Exception {
        assertThat(RetrievalSettingsResolver.resolve(null, null, null).weakHitThreshold()).isEqualTo(0.5);
        JsonNode kb = json("{\"weakHitThreshold\":0.7}");
        assertThat(RetrievalSettingsResolver.resolve(kb, null, null).weakHitThreshold()).isEqualTo(0.7);
        assertThat(RetrievalSettingsResolver.resolve(kb, null, json("{\"weakHitThreshold\":0.3}")).weakHitThreshold()).isEqualTo(0.3);
        assertThat(RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"weakHitThreshold\":0.65}"), id -> false, id -> false)
                .get("weakHitThreshold").asDouble()).isEqualTo(0.65);
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"weakHitThreshold\":1.2}"), id -> false, id -> false))
                .hasMessageContaining("weakHitThreshold");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeAgentOverride(json("{\"weakHitThreshold\":-1}"), id -> false))
                .hasMessageContaining("weakHitThreshold");
        assertThat(RetrievalSettingsResolver.fromYaml(RetrievalSettingsResolver.toYaml(kb, id -> null), s -> null, x -> { }))
                .isEqualTo(kb);
    }
}
