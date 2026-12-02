package com.platform.application.modelconfig;

import com.platform.application.modelconfig.ModelCapabilityService.ModelCapabilities;
import com.platform.domain.Provider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Plain unit coverage (no Spring context, no persistence — this service has none) for the static
 * capability rule table backing {@code GET /api/v1/model-capabilities}. See
 * {@link ModelCapabilityService}'s class javadoc for why this table is deliberately narrow.
 */
class ModelCapabilityServiceTest {

    private final ModelCapabilityService service = new ModelCapabilityService();

    @Test
    void openAiReasoningModelRejectsTemperature() {
        ModelCapabilities result = service.resolve(Provider.OPENAI, "gpt-5-mini");

        assertEquals(new ModelCapabilities(false, true), result);
    }

    @Test
    void openAiReasoningModelPrefixIsCaseInsensitive() {
        ModelCapabilities result = service.resolve(Provider.OPENAI, "O3-mini");

        assertEquals(new ModelCapabilities(false, true), result);
    }

    @Test
    void openAiNonReasoningModelSupportsTemperature() {
        ModelCapabilities result = service.resolve(Provider.OPENAI, "gpt-4o-mini");

        assertEquals(new ModelCapabilities(true, true), result);
    }

    @Test
    void anthropicSupportsBothRegardlessOfModel() {
        ModelCapabilities result = service.resolve(Provider.ANTHROPIC, "claude-opus-4-5");

        assertEquals(new ModelCapabilities(true, true), result);
    }

    @Test
    void blankOrNullModelNameFallsBackToProviderDefaults() {
        assertEquals(new ModelCapabilities(true, true), service.resolve(Provider.OPENAI, null));
        assertEquals(new ModelCapabilities(true, true), service.resolve(Provider.OPENAI, "  "));
        assertEquals(new ModelCapabilities(true, true), service.resolve(Provider.ANTHROPIC, null));
    }
}
