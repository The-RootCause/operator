package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.TestRequiredException;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.FieldSpec;
import com.platform.application.modelconnection.ModelConnectionDtos.Limits;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The facade: save requires a passing test run, wizard fields, summary copy, wire shapes. */
class ModelConnectionServiceTest {

    private final UUID projectId = UUID.randomUUID();
    private ModelConnectionService service;
    private TestRunRegistry registry;
    private ModelConnectionRepository connectionRepository;

    @BeforeEach
    void setUp() {
        connectionRepository = mock(ModelConnectionRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ProjectEntity project = new ProjectEntity();
        project.setId(projectId);
        project.setOrganizationId(UUID.randomUUID());
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        ModelConnectionFixture fixture = new ModelConnectionFixture(connectionRepository, mock(ModelConfigRepository.class), projects);
        registry = fixture.testRunRegistry;
        service = fixture.service;
    }

    // ---- test-required enforcement --------------------------------------------------------------------

    @Test
    void saveWithoutATestRunIsRejected() {
        assertThatThrownBy(() -> service.create(projectId, payload(null, "gpt-4.1"), "admin"))
                .isInstanceOf(TestRequiredException.class);
        verifyNoInteractions(connectionRepository);
    }

    @Test
    void saveWithATestRunForADifferentPayloadIsRejected() {
        String testRunId = registry.record(projectId, ConnectionType.LANGUAGE_MODEL,
                service.hash(payload(null, "gpt-4.1-mini")), true, Set.of());
        assertThatThrownBy(() -> service.create(projectId, payload(testRunId, "gpt-4.1"), "admin"))
                .isInstanceOf(TestRequiredException.class)
                .hasMessageContaining("changed");
    }

    @Test
    void saveWithAFailedTestRunIsRejected() {
        ConnectionPayload p = payload(null, "gpt-4.1");
        String testRunId = registry.record(projectId, ConnectionType.LANGUAGE_MODEL, service.hash(p), false, Set.of());
        assertThatThrownBy(() -> service.create(projectId, withRun(p, testRunId), "admin"))
                .isInstanceOf(TestRequiredException.class);
    }

    // ---- catalog and wizard fields -------------------------------------------------------------------

    @Test
    void everyGaLanguageModelCatalogEntryHasAnImplementation() {
        new ConnectionsCatalog().entries().stream()
                .filter(e -> e.type() == ConnectionType.LANGUAGE_MODEL && e.status() == ConnectionsCatalog.Status.GA)
                .forEach(e -> assertThat(LanguageModelProviders.find(e.provider())).as(e.provider()).isPresent());
    }

    @Test
    void fieldsFollowTheProvider() {
        assertThat(service.fields("VERTEX_AI")).extracting(FieldSpec::key).containsExactly("cloudProject", "region", "credentialRef");
        assertThat(service.fields("GROQ")).filteredOn(f -> f.key().equals("baseUrl")).first()
                .satisfies(f -> assertThat(f.placeholder()).isEqualTo("https://api.groq.com/openai/v1"));
        assertThat(service.fields("BEDROCK")).filteredOn(f -> f.key().equals("region")).first()
                .satisfies(f -> assertThat(f.options()).contains("eu-central-1"));
    }

    // ---- summary subtitle ------------------------------------------------------------------------------

    @Test
    void subtitleFollowsTheDesignCopy() {
        var chatDefault = new ModelConnectionDtos.ConnectionModelView(UUID.randomUUID(), "a", "CHAT", true, "DEFAULT_CHAT", null, null);
        var plain = new ModelConnectionDtos.ConnectionModelView(UUID.randomUUID(), "b", "CHAT", true, null, null, null);
        var embeddingDefault = new ModelConnectionDtos.ConnectionModelView(UUID.randomUUID(), "c", "EMBEDDING", true,
                "DEFAULT_EMBEDDING", null, 3072);
        assertThat(ModelConnectionSummaryProvider.subtitle(List.of(chatDefault, plain, plain))).isEqualTo("3 models · default for agents");
        assertThat(ModelConnectionSummaryProvider.subtitle(List.of(plain))).isEqualTo("1 model");
        assertThat(ModelConnectionSummaryProvider.subtitle(List.of(chatDefault, embeddingDefault)))
                .isEqualTo("2 models · default for agents and knowledge");
    }

    @Test
    void roleIsAlwaysSerializedEvenWhenNull() throws Exception {
        var view = new ModelConnectionDtos.ConnectionModelView(UUID.randomUUID(), "gpt-4.1", "CHAT_TOOLS", true, null, 1_047_576, null);
        String json = new ObjectMapper().writeValueAsString(view);
        assertThat(json).contains("\"role\":null").doesNotContain("dimensions");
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
