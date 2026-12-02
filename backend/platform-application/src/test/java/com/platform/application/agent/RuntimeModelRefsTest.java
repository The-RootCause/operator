package com.platform.application.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.TestProviders;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.Provider;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Model references inside an agent's runtime block (reply-check verifier, retrieval query rewrite,
 * LLM re-ranker): slugs or ids on input, ids in storage, slugs in agent.yaml.
 */
class RuntimeModelRefsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ModelConfigRepository repository = mock(ModelConfigRepository.class);
    private final ProjectChatModelRefResolver resolver =
            new ProjectChatModelRefResolver(repository, TestProviders.of(new ModelConfigRefs(repository)));
    private final UUID project = UUID.randomUUID();

    {
        when(repository.findByProjectIdAndSlug(any(), anyString())).thenReturn(Optional.empty());
        when(repository.findByProjectIdIsNullAndSlug(anyString())).thenReturn(Optional.empty());
    }

    private ModelConfigEntity chat(String slug) {
        ModelConfigEntity mc = ModelConfigEntity.builder().id(UUID.randomUUID()).projectId(project)
                .provider(Provider.OPENAI).modelName(slug).slug(slug).kind("CHAT").build();
        when(repository.findById(mc.getId())).thenReturn(Optional.of(mc));
        when(repository.findByProjectIdAndSlug(project, slug)).thenReturn(Optional.of(mc));
        return mc;
    }

    private static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    @Test
    void slugsInEveryModelRefPathResolveToIdsAndThenValidate() throws Exception {
        ModelConfigEntity verifier = chat("verifier");
        ModelConfigEntity rewrite = chat("rewrite");
        ModelConfigEntity rerank = chat("rerank");
        JsonNode raw = json("""
                {"guardrails": {"grounding": {"modelConfigId": "verifier"}},
                 "retrieval": {"queryTransform": {"enabled": true, "modelConfig": "rewrite"},
                               "llmRerankModelConfigId": "rerank"}}""");
        JsonNode stored = RuntimeOptionsInput.canonicalOrThrow(RuntimeOptionsInput.resolveModelRefs(raw, project, resolver));
        assertEquals(verifier.getId().toString(), stored.at("/guardrails/grounding/modelConfigId").asText());
        assertEquals(rewrite.getId().toString(), stored.at("/retrieval/queryTransform/modelConfig").asText());
        assertEquals(rerank.getId().toString(), stored.at("/retrieval/llmRerankModelConfigId").asText());
        // the request body is not mutated
        assertEquals("rewrite", raw.at("/retrieval/queryTransform/modelConfig").asText());
    }

    @Test
    void anUnknownRetrievalModelIsA400OnItsPath() throws Exception {
        InvalidFieldException e = assertThrows(InvalidFieldException.class, () -> RuntimeOptionsInput.resolveModelRefs(
                json("{\"retrieval\": {\"llmRerankModelConfigId\": \"nope\"}}"), project, resolver));
        assertEquals("runtime.retrieval.llmRerankModelConfigId", e.field());
        e = assertThrows(InvalidFieldException.class, () -> RuntimeOptionsInput.resolveModelRefs(
                json("{\"retrieval\": {\"queryTransform\": {\"enabled\": true, \"modelConfig\": \"nope\"}}}"), project, resolver));
        assertEquals("runtime.retrieval.queryTransform.modelConfig", e.field());
    }

    @Test
    void mapModelRefsRewritesOnlyKnownPathsForTheYamlBoundary() throws Exception {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<String, String> slugs = Map.of(a.toString(), "small-chat", b.toString(), "reranker");
        JsonNode stored = json("{\"directTool\": {\"tool\": \"x\", \"message\": \"" + a + "\"},"
                + " \"guardrails\": {\"grounding\": {\"modelConfigId\": \"" + a + "\"}},"
                + " \"retrieval\": {\"queryTransform\": true, \"llmRerankModelConfigId\": \"" + b + "\"}}");
        JsonNode yaml = RuntimeOptionsInput.mapModelRefs(stored, slugs::get);
        assertEquals("small-chat", yaml.at("/guardrails/grounding/modelConfigId").asText());
        assertEquals("reranker", yaml.at("/retrieval/llmRerankModelConfigId").asText());
        assertEquals(a.toString(), yaml.at("/directTool/message").asText());
        assertEquals(true, yaml.at("/retrieval/queryTransform").asBoolean());

        JsonNode noRefs = json("{\"inheritGuardrails\": false}");
        assertSame(noRefs, RuntimeOptionsInput.mapModelRefs(noRefs, slugs::get));
    }
}
