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

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@code runtime.guardrails.grounding.modelConfigId} is checked against the agent's project on save. */
class GroundingModelRefValidationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ModelConfigRepository repository = mock(ModelConfigRepository.class);
    private final ModelConfigRefs modelConfigRefs = mock(ModelConfigRefs.class);
    private final ProjectChatModelRefResolver resolver =
            new ProjectChatModelRefResolver(repository, TestProviders.of(modelConfigRefs));
    private final UUID project = UUID.randomUUID();

    private ModelConfigEntity config(UUID projectId, String modelName, String kind) {
        ModelConfigEntity mc = ModelConfigEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .provider(Provider.OPENAI).modelName(modelName).kind(kind).build();
        when(repository.findById(mc.getId())).thenReturn(Optional.of(mc));
        return mc;
    }

    private JsonNode runtime(String ref) throws Exception {
        return RuntimeOptionsInput.canonicalOrThrow(JSON.readTree(
                "{\"guardrails\": {\"grounding\": {\"modelConfigId\": \"" + ref + "\"}}}"));
    }

    @Test
    void aChatModelOfTheProjectOrPlatformIsAccepted() throws Exception {
        ModelConfigEntity own = config(project, "small-chat", "CHAT");
        JsonNode canonical = runtime(own.getId().toString());
        assertSame(canonical, RuntimeOptionsInput.resolveModelRefs(canonical, project, resolver));
        ModelConfigEntity platformWide = config(null, "shared-chat", null);
        JsonNode shared = runtime(platformWide.getId().toString());
        assertEquals(shared, RuntimeOptionsInput.resolveModelRefs(shared, project, resolver));
    }

    @Test
    void anotherProjectsModelAnEmbeddingModelOrAnUnknownRefIsA400() throws Exception {
        ModelConfigEntity foreign = config(UUID.randomUUID(), "small-chat", "CHAT");
        ModelConfigEntity embedding = config(project, "text-embedding-3-small", "EMBEDDING");
        for (String ref : new String[]{foreign.getId().toString(), embedding.getId().toString(),
                UUID.randomUUID().toString(), "small-chat"}) {
            JsonNode canonical = runtime(ref);
            InvalidFieldException e = assertThrows(InvalidFieldException.class,
                    () -> RuntimeOptionsInput.resolveModelRefs(canonical, project, resolver), ref);
            assertEquals("runtime.guardrails.grounding.modelConfigId", e.field());
        }
    }

    @Test
    void aNonIdReferenceResolvesThroughTheLookupSeamAndIsStoredAsTheId() throws Exception {
        ModelConfigEntity own = config(project, "small-chat", "CHAT");
        when(modelConfigRefs.resolve(project, "small-chat")).thenReturn(Optional.of(own));
        JsonNode stored = RuntimeOptionsInput.resolveModelRefs(runtime("small-chat"), project, resolver);
        assertEquals(own.getId().toString(), stored.get("guardrails").get("grounding").get("modelConfigId").asText());
    }

    @Test
    void optionsWithoutANamedVerifierPassThrough() throws Exception {
        JsonNode auto = RuntimeOptionsInput.canonicalOrThrow(JSON.readTree("{\"guardrails\": {\"grounding\": true}}"));
        assertSame(auto, RuntimeOptionsInput.resolveModelRefs(auto, project, resolver));
        assertNull(RuntimeOptionsInput.resolveModelRefs(null, project, resolver));
        assertTrue(RuntimeOptionsInput.resolveModelRefs(auto, project, null).has("guardrails"));
    }
}
