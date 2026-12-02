package com.platform.application.modelconnection;

import com.platform.application.modelconnection.ModelConnectionDtos.DiscoveredModel;
import com.platform.domain.Provider;
import com.platform.langchain4j.discovery.ModelDiscoveryClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Discovered models → wizard rows, and the UI copy for failed provider calls. */
class ModelConnectionDiscoveryTest {

    private ModelConnectionDiscovery discovery;

    @BeforeEach
    void setUp() {
        discovery = new ModelConnectionFixture().discovery;
    }

    @Test
    void discoverDropsNonTextModelsEnrichesFromRegistryAndSortsKnownFirst() {
        List<DiscoveredModel> models = discovery.mapDiscovered(Provider.OPENAI, List.of(
                raw("my-finetune"), raw("gpt-4.1"), raw("dall-e-3"), raw("whisper-1"), raw("text-embedding-3-large"),
                raw("gpt-4.1"), raw("omni-moderation-latest"), raw("o4-mini")));

        assertThat(models).extracting(DiscoveredModel::id)
                .containsExactly("gpt-4.1", "o4-mini", "text-embedding-3-large", "my-finetune");
        DiscoveredModel gpt = models.get(0);
        assertThat(gpt.kind()).isEqualTo("CHAT_TOOLS");
        assertThat(gpt.contextTokens()).isEqualTo(1_047_576);
        assertThat(gpt.dimensions()).isNull();
        assertThat(models.get(1).kind()).isEqualTo("REASONING");
        DiscoveredModel embedding = models.get(2);
        assertThat(embedding.kind()).isEqualTo("EMBEDDING");
        assertThat(embedding.dimensions()).isEqualTo(3072);
        // Wizard defaults: best chat + best embedding are suggested, nothing else.
        assertThat(models).filteredOn(m -> Boolean.TRUE.equals(m.suggested())).extracting(DiscoveredModel::id)
                .containsExactlyInAnyOrder("gpt-4.1", "text-embedding-3-large");
        // Unknown model: CHAT fallback, no context.
        assertThat(models.get(3).kind()).isEqualTo("CHAT");
        assertThat(models.get(3).contextTokens()).isNull();
    }

    @Test
    void discoverUsesProviderKindAndAzureUnderlyingModel() {
        List<DiscoveredModel> bedrock = discovery.mapDiscovered(Provider.BEDROCK, List.of(
                new ModelDiscoveryClient.DiscoveredModel("amazon.titan-embed-text-v2:0", "EMBEDDING", null),
                new ModelDiscoveryClient.DiscoveredModel("us.anthropic.claude-sonnet-4-20250514-v1:0", null, null)));
        assertThat(bedrock).filteredOn(m -> m.id().startsWith("amazon")).first()
                .satisfies(m -> {
                    assertThat(m.kind()).isEqualTo("EMBEDDING");
                    assertThat(m.dimensions()).isEqualTo(1024);
                });
        assertThat(bedrock).filteredOn(m -> m.id().contains("claude")).first()
                .satisfies(m -> assertThat(m.contextTokens()).isEqualTo(200_000));

        List<DiscoveredModel> azure = discovery.mapDiscovered(Provider.AZURE_OPENAI, List.of(
                new ModelDiscoveryClient.DiscoveredModel("prod-embeddings", null, "text-embedding-3-small")));
        assertThat(azure.get(0).id()).isEqualTo("prod-embeddings");
        assertThat(azure.get(0).kind()).isEqualTo("EMBEDDING");
        assertThat(azure.get(0).dimensions()).isEqualTo(1536);
    }

    @Test
    void failuresReadAsFriendlySentences() {
        assertThat(ModelConnectionDiscovery.friendlyFailure("OpenAI", 401, "401 invalid key"))
                .isEqualTo("OpenAI rejected this key (401). Check that it's active and has access to the models API.");
        assertThat(ModelConnectionDiscovery.friendlyFailure("Anthropic", 403, null)).contains("refused access (403)");
        assertThat(ModelConnectionDiscovery.friendlyFailure("The endpoint", 404, null)).contains("Check the base URL");
        assertThat(ModelConnectionDiscovery.friendlyFailure("Groq", 503, null)).contains("server error (503)");
        assertThat(ModelConnectionDiscovery.friendlyFailure("The endpoint", null, "Could not reach host.docker.internal:28999"))
                .isEqualTo("Couldn't reach host.docker.internal:28999. Is the server running?");
        assertThat(discovery.friendlyFailure("OPENAI", new ModelDiscoveryClient.DiscoveryResult(false, 401, "401 invalid key", 5,
                List.of()))).startsWith("OpenAI rejected this key (401)");
    }

    private static ModelDiscoveryClient.DiscoveredModel raw(String id) {
        return new ModelDiscoveryClient.DiscoveredModel(id, null, null);
    }
}
