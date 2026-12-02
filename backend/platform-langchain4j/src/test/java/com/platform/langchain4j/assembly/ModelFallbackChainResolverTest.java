package com.platform.langchain4j.assembly;

import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for the fallback-model-chains feature's runtime chain-walking/cycle-detection
 * logic — see {@link ModelFallbackChainResolver}'s javadoc for why this is pure/framework-free and
 * why the runtime guard exists alongside {@code ModelConfigQueryService}'s save-time validation.
 */
class ModelFallbackChainResolverTest {

    private static ModelConfig modelConfig(UUID id, UUID fallbackId) {
        return new ModelConfig(id, null, Provider.OPENAI, "gpt-4o", null, null, fallbackId,
                ModelConfig.DEFAULT_MAX_RETRIES, ModelConfig.DEFAULT_RETRY_INITIAL_DELAY_MS,
                ModelConfig.DEFAULT_RETRY_BACKOFF_MULTIPLIER);
    }

    @Test
    void singleModelWithNoFallbackResolvesToChainOfOne() {
        UUID id = UUID.randomUUID();
        ModelConfig primary = modelConfig(id, null);

        List<ModelConfig> chain = ModelFallbackChainResolver.resolveChain(primary, ignored -> Optional.empty());

        assertEquals(List.of(primary), chain);
    }

    @Test
    void resolvesMultiHopChainInOrder() {
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        UUID cId = UUID.randomUUID();
        ModelConfig c = modelConfig(cId, null);
        ModelConfig b = modelConfig(bId, cId);
        ModelConfig a = modelConfig(aId, bId);
        Map<UUID, ModelConfig> byId = Map.of(aId, a, bId, b, cId, c);

        List<ModelConfig> chain = ModelFallbackChainResolver.resolveChain(a, id -> Optional.ofNullable(byId.get(id)));

        assertEquals(List.of(a, b, c), chain);
    }

    @Test
    void directSelfReferenceIsDetectedAsACycle() {
        UUID id = UUID.randomUUID();
        ModelConfig selfReferencing = modelConfig(id, id);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ModelFallbackChainResolver.resolveChain(selfReferencing, unused -> Optional.of(selfReferencing)));
        assertTrue(error.getMessage().contains(id.toString()));
    }

    @Test
    void threeHopCycleIsDetected() {
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        UUID cId = UUID.randomUUID();
        Map<UUID, ModelConfig> byId = new HashMap<>();
        ModelConfig a = modelConfig(aId, bId);
        ModelConfig b = modelConfig(bId, cId);
        ModelConfig c = modelConfig(cId, aId); // closes the cycle back to A
        byId.put(aId, a);
        byId.put(bId, b);
        byId.put(cId, c);

        assertThrows(IllegalStateException.class,
                () -> ModelFallbackChainResolver.resolveChain(a, id -> Optional.ofNullable(byId.get(id))));
    }

    @Test
    void unresolvableFallbackTargetEndsTheChainRatherThanFailing() {
        UUID aId = UUID.randomUUID();
        UUID missingId = UUID.randomUUID();
        ModelConfig a = modelConfig(aId, missingId);

        List<ModelConfig> chain = ModelFallbackChainResolver.resolveChain(a, id -> Optional.empty());

        assertEquals(List.of(a), chain);
    }
}
