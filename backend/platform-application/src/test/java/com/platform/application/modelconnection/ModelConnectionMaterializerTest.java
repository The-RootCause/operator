package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconnection.ModelConnectionDtos.PromptCache;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Connection settings materialized onto model rows (prompt caching, docs/prompt-caching.md). */
class ModelConnectionMaterializerTest {

    private ModelConnectionMaterializer materializer;

    @BeforeEach
    void setUp() {
        materializer = new ModelConnectionFixture().materializer;
    }

    @Test
    void promptCacheIsMaterializedOnlyWhileEnabled() {
        ModelConnectionEntity c = ModelConnectionEntity.builder().provider("ANTHROPIC").maxOutputTokens(512).build();
        ObjectNode before = materializer.materializeParams(null, c, ModelKind.CHAT);
        assertThat(before.has("promptCache")).isFalse();

        c.setPromptCache(materializer.promptCacheJson(new PromptCache(true, "1h")));
        ObjectNode on = materializer.materializeParams(before, c, ModelKind.CHAT);
        assertThat(on.get("promptCache").toString()).isEqualTo("{\"enabled\":true,\"ttl\":\"1h\"}");
        ObjectNode embedding = materializer.materializeParams(null, c, ModelKind.EMBEDDING);
        assertThat(embedding.has("promptCache")).isFalse();

        // Turning it off again gives back exactly the params a connection without caching has.
        c.setPromptCache(materializer.promptCacheJson(new PromptCache(false, "1h")));
        assertThat(c.getPromptCache()).isNull();
        assertThat(materializer.materializeParams(on, c, ModelKind.CHAT)).isEqualTo(before);
    }

    @Test
    void promptCacheDefaultsTo5m() {
        assertThat(materializer.promptCacheJson(new PromptCache(true, null)).toString())
                .isEqualTo("{\"enabled\":true,\"ttl\":\"5m\"}");
        assertThat(materializer.promptCacheJson(null)).isNull();
        assertThat(ModelConnectionViews.promptCacheView(null)).isNull();
    }
}
