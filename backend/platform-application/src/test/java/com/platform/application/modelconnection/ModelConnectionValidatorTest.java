package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRequiredException;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.EnvironmentSelection;
import com.platform.application.modelconnection.ModelConnectionDtos.Limits;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.application.modelconnection.ModelConnectionDtos.PromptCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Payload rules and the test-run hash shared by the draft test and the save. */
class ModelConnectionValidatorTest {

    private final UUID projectId = UUID.randomUUID();
    private ModelConnectionValidator validator;
    private TestRunRegistry registry;

    @BeforeEach
    void setUp() {
        ModelConnectionFixture fixture = new ModelConnectionFixture();
        registry = fixture.testRunRegistry;
        validator = fixture.validator;
    }

    // ---- test-required enforcement --------------------------------------------------------------------

    @Test
    void passingTestRunForAnotherProjectIsRejected() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        String testRunId = registry.record(UUID.randomUUID(), ConnectionType.LANGUAGE_MODEL, validator.hash(p), true, Set.of());
        assertThatThrownBy(() -> validator.requireTested(projectId, withRun(p, testRunId)))
                .isInstanceOf(TestRequiredException.class);
    }

    @Test
    void passingTestRunForTheSamePayloadIsAccepted() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        String testRunId = registry.record(projectId, ConnectionType.LANGUAGE_MODEL, validator.hash(p), true, Set.of());
        validator.requireTested(projectId, withRun(p, testRunId)); // no exception
    }

    @Test
    void hashIgnoresNameEnvironmentsAndTestRunIdButNotModelsOrLimits() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        ConnectionPayload renamed = new ConnectionPayload(p.provider(), "My OpenAI", p.credentialRef(), null, null, null, null, null,
                p.models(), p.limits(), null, List.of(new EnvironmentSelection(UUID.randomUUID(), false)), "run-1");
        assertThat(validator.hash(renamed)).isEqualTo(validator.hash(p));
        ConnectionPayload otherLimits = new ConnectionPayload(p.provider(), p.name(), p.credentialRef(), null, null, null, null,
                null, p.models(), new Limits(4096, 30, 2, null), null, null, null);
        assertThat(validator.hash(otherLimits)).isNotEqualTo(validator.hash(p));
    }

    @Test
    void hashIsUnchangedWithoutPromptCacheAndChangesWithIt() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        ConnectionPayload withNullCache = new ConnectionPayload(p.provider(), p.name(), p.credentialRef(), null, null, null, null,
                null, p.models(), p.limits() == null ? null : new Limits(p.limits().maxOutputTokens(), p.limits().timeoutSeconds(),
                p.limits().retries(), null), null, null, null);
        assertThat(validator.hash(withNullCache)).isEqualTo(validator.hash(p));
        // The wire shape of limits without caching is unchanged (nulls kept, no promptCache key).
        assertThat(new ObjectMapper().valueToTree(new Limits(null, 30, 2, null)).toString())
                .isEqualTo("{\"maxOutputTokens\":null,\"timeoutSeconds\":30,\"retries\":2}");
        ConnectionPayload cached = new ConnectionPayload(p.provider(), p.name(), p.credentialRef(), null, null, null, null, null,
                p.models(), new Limits(null, null, null, new PromptCache(true, "5m")), null, null, null);
        assertThat(validator.hash(cached)).isNotEqualTo(validator.hash(p));
    }

    // ---- payload rules ---------------------------------------------------------------------------------

    @Test
    void promptCacheRejectsUnknownTtlsAndUnsupportedProviders() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        ConnectionPayload badTtl = new ConnectionPayload(p.provider(), p.name(), p.credentialRef(), null, null, null, null, null,
                p.models(), new Limits(null, null, null, new PromptCache(true, "10m")), null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "OPENAI", badTtl, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("promptCache.ttl");

        ConnectionPayload groq = new ConnectionPayload("GROQ", p.name(), p.credentialRef(), null, null, null, null, null,
                p.models(), new Limits(null, null, null, new PromptCache(true, "5m")), null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "GROQ", groq, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Prompt caching isn't available");
    }

    @Test
    void rolesMustMatchModelKinds() {
        ConnectionPayload chatAsEmbedding = new ConnectionPayload("OPENAI", null, "secrets.OPENAI_KEY", null, null, null, null,
                null, List.of(new ModelSelection("gpt-4.1", true, "DEFAULT_EMBEDDING", null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "OPENAI", chatAsEmbedding, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("isn't an embedding model");

        ConnectionPayload twoDefaults = new ConnectionPayload("OPENAI", null, "secrets.OPENAI_KEY", null, null, null, null, null,
                List.of(new ModelSelection("gpt-4.1", true, "DEFAULT_CHAT", null),
                        new ModelSelection("gpt-4.1-mini", true, "DEFAULT_CHAT", null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "OPENAI", twoDefaults, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Only one default");
    }

    @Test
    void providerSpecificFieldsAreRequired() {
        ConnectionPayload noBaseUrl = new ConnectionPayload("OPENAI_COMPATIBLE", null, null, null, null, null, null, null,
                List.of(new ModelSelection("llama3.3", true, null, null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "OPENAI_COMPATIBLE", noBaseUrl, null))
                .hasMessageContaining("Base URL");

        ConnectionPayload noProject = new ConnectionPayload("VERTEX_AI", null, null, null, null, null, "europe-west4", null,
                List.of(new ModelSelection("gemini-2.5-flash", true, null, null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "VERTEX_AI", noProject, null))
                .hasMessageContaining("GCP project id");

        ConnectionPayload noKey = new ConnectionPayload("ANTHROPIC", null, null, null, null, null, null, null,
                List.of(new ModelSelection("claude-sonnet-4-5", true, null, null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "ANTHROPIC", noKey, null))
                .hasMessageContaining("credentialRef is required");

        ConnectionPayload pastedWithoutName = new ConnectionPayload("OPENAI", null, null, "sk-test-1234-not-real", null, null, null, null,
                List.of(new ModelSelection("gpt-4.1", true, null, null)), null, null, null, null);
        assertThatThrownBy(() -> validator.validatePayload(projectId, "OPENAI", pastedWithoutName, null))
                .hasMessageContaining("Name the secret");
    }

    @Test
    void comingSoonOrUnknownProvidersAreRejected() {
        assertThatThrownBy(() -> validator.normalizeProvider("NOT_A_PROVIDER")).isInstanceOf(IllegalArgumentException.class);
        assertThat(validator.normalizeProvider("vertex_ai")).isEqualTo("VERTEX_AI");
        assertThat(validator.normalizeProvider("ollama")).isEqualTo("OLLAMA");
    }

    // ---------------------------------------------------------------------------------------------------

    private static ConnectionPayload payload(String testRunId, String model) {
        return new ConnectionPayload("OPENAI", "OpenAI", "secrets.OPENAI_KEY", null, null, null, null, null,
                List.of(new ModelSelection(model, true, "DEFAULT_CHAT", null)), new Limits(2048, 30, 2, null), null, null, testRunId);
    }

    private static ConnectionPayload withRun(ConnectionPayload p, String testRunId) {
        return new ConnectionPayload(p.provider(), p.name(), p.credentialRef(), p.secretValue(), p.baseUrl(), p.apiVersion(),
                p.region(), p.cloudProject(), p.models(), p.limits(), p.fallback(), p.environments(), testRunId);
    }
}
