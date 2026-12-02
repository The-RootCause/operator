package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.integration.RetrievalSettings;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrievalSettingsResolverTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID kbReranker = UUID.randomUUID();
    private final UUID agentReranker = UUID.randomUUID();

    private JsonNode json(String s) throws Exception {
        return mapper.readTree(s);
    }

    private RetrievalSettingsResolver.RerankerDefaults defaults(UUID id) {
        return id.equals(kbReranker) ? new RetrievalSettingsResolver.RerankerDefaults(40, 4, 0.3)
                : new RetrievalSettingsResolver.RerankerDefaults(10, 2, null);
    }

    @Test
    void defaults_and_legacyChunkingKnobs() throws Exception {
        assertThat(RetrievalSettingsResolver.resolve(null, null, null)).isEqualTo(RetrievalSettings.defaults());
        RetrievalSettings legacy = RetrievalSettingsResolver.resolve(null, json("{\"maxResults\":8,\"minScore\":0.4}"), null);
        assertThat(legacy.topK()).isEqualTo(8);
        assertThat(legacy.minScore()).isEqualTo(0.4);
    }

    @Test
    void order_agentOverride_then_kb_then_rerankerDefaults_then_defaults() throws Exception {
        JsonNode kb = json("{\"topK\":6,\"minScore\":0.5,\"rerankerId\":\"" + kbReranker + "\"}");
        RetrievalSettings kbOnly = RetrievalSettingsResolver.resolve(kb, null, null, this::defaults);
        assertThat(kbOnly.rerankerId()).isEqualTo(kbReranker);
        assertThat(kbOnly.rerankCandidates()).isEqualTo(40);
        assertThat(kbOnly.rerankKeepTop()).isEqualTo(4);
        assertThat(kbOnly.rerankMinScore()).isEqualTo(0.3);

        RetrievalSettings agent = RetrievalSettingsResolver.resolve(kb, null,
                json("{\"topK\":3,\"rerankerId\":\"" + agentReranker + "\",\"rerankKeepTop\":1}"), this::defaults);
        assertThat(agent.topK()).isEqualTo(3);
        assertThat(agent.rerankerId()).isEqualTo(agentReranker);
        assertThat(agent.rerankKeepTop()).isEqualTo(1);
        assertThat(agent.rerankCandidates()).isEqualTo(10);

        RetrievalSettings none = RetrievalSettingsResolver.resolve(kb, null, json("{\"rerankerId\":\"none\"}"), this::defaults);
        assertThat(none.rerankerId()).isNull();
        assertThat(none.topK()).isEqualTo(6);

        RetrievalSettings kbWins = RetrievalSettingsResolver.resolve(
                json("{\"rerankerId\":\"" + kbReranker + "\",\"rerankKeepTop\":7,\"rerankMinScore\":0.1}"), null, null, this::defaults);
        assertThat(kbWins.rerankKeepTop()).isEqualTo(7);
        assertThat(kbWins.rerankMinScore()).isEqualTo(0.1);
    }

    @Test
    void validation() throws Exception {
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"topK\":0}"), id -> true))
                .hasMessageContaining("between 1");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"rerankerId\":\"" + kbReranker + "\"}"), id -> false))
                .hasMessageContaining("this project");
        assertThatThrownBy(() -> RetrievalSettingsResolver.normalizeKbRetrieval(json("{\"bogus\":1}"), id -> true))
                .hasMessageContaining("Unknown");
        assertThat(RetrievalSettingsResolver.normalizeAgentOverride(json("{\"rerankerId\":\"none\"}"), id -> false).get("rerankerId").asText())
                .isEqualTo("none");
        assertThat(RetrievalSettingsResolver.normalizeKbRetrieval(json("{}"), id -> true)).isNull();
    }

    @Test
    void yamlRoundTrip_usesSlugs() throws Exception {
        JsonNode db = json("{\"topK\":6,\"minScore\":0.5,\"rerankerId\":\"" + kbReranker
                + "\",\"rerankCandidates\":30,\"rerankKeepTop\":4,\"rerankMinScore\":0.25}");
        Map<String, Object> yaml = RetrievalSettingsResolver.toYaml(db, id -> id.equals(kbReranker) ? "cohere-rerank" : null);
        assertThat(yaml).containsEntry("reranker", "cohere-rerank").containsEntry("top_k", 6).containsEntry("rerank_keep_top", 4);
        JsonNode back = RetrievalSettingsResolver.fromYaml(yaml, slug -> "cohere-rerank".equals(slug) ? kbReranker : null, s -> { });
        assertThat(back).isEqualTo(db);
        StringBuilder unresolved = new StringBuilder();
        JsonNode lost = RetrievalSettingsResolver.fromYaml(Map.of("reranker", "gone"), slug -> null, unresolved::append);
        assertThat(lost).isNull();
        assertThat(unresolved.toString()).isEqualTo("gone");
    }
}
