package com.platform.application.modelconnection;

import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.domain.Provider;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModelConnectionViewsTest {

    @Test
    void storedKindWinsExceptTheMigrationsCoarseChatGuess() {
        ModelCapabilityService registry = new ModelCapabilityService();
        assertThat(ModelConnectionViews.effectiveKind("CHAT", registry.describe(Provider.OPENAI, "gpt-4o-mini"))).isEqualTo("CHAT_TOOLS");
        assertThat(ModelConnectionViews.effectiveKind("CHAT", registry.describe(Provider.OPENAI, "my-finetune"))).isEqualTo("CHAT");
        assertThat(ModelConnectionViews.effectiveKind("REASONING", registry.describe(Provider.OPENAI, "gpt-4o-mini"))).isEqualTo("REASONING");
        assertThat(ModelConnectionViews.effectiveKind(null, registry.describe(Provider.OPENAI, "text-embedding-3-small"))).isEqualTo("EMBEDDING");
    }
}
