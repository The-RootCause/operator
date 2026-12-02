package com.platform.application.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRequiredException;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.observability.ObservabilityDestinationService.DestinationInput;
import com.platform.application.validation.InvalidFieldException;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ProjectDestinationRouter;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ObservabilityDestinationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ObservabilityDestinationServiceTest {

    private final UUID projectId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();
    private final UUID envMain = UUID.randomUUID();
    private final UUID envStaging = UUID.randomUUID();
    private ObservabilityDestinationRepository repository;
    private AuditService audit;
    private ProjectDestinationRouter router;
    private TestRunRegistry runs;
    private ObservabilityDestinationService service;
    private ObservabilityDestinationService strictService;
    private final Map<UUID, ObservabilityDestinationEntity> rows = new HashMap<>();

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        repository = mock(ObservabilityDestinationRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        ProjectEntity project = new ProjectEntity();
        project.setId(projectId);
        project.setOrganizationId(orgId);
        project.setName("Support bot");
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(repository.save(any())).thenAnswer(inv -> {
            ObservabilityDestinationEntity e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(UUID.randomUUID());
            }
            rows.put(e.getId(), e);
            return e;
        });
        when(repository.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get((UUID) inv.getArgument(0))));
        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        EnvironmentEntity main = new EnvironmentEntity();
        main.setId(envMain);
        EnvironmentEntity staging = new EnvironmentEntity();
        staging.setId(envStaging);
        when(environments.findByProjectId(projectId)).thenReturn(List.of(main, staging));
        audit = mock(AuditService.class);
        router = mock(ProjectDestinationRouter.class);
        ObjectProvider<ProjectDestinationRouter> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(router);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        runs = new TestRunRegistry();
        service = new ObservabilityDestinationService(repository, projects, environments, ObservabilityTestSupport.policy(true),
                ObservabilityTestSupport.fakeCipher(), audit, json, provider, runs);
        strictService = new ObservabilityDestinationService(repository, projects, environments, ObservabilityTestSupport.policy(false),
                ObservabilityTestSupport.fakeCipher(), audit, json, provider, runs);
    }

    private static DestinationInput wizard(String name, String preset, String endpoint, String region, Map<String, String> fields) {
        return new DestinationInput(name, preset, endpoint, null, region, fields, null, null, null, null, null);
    }

    private static DestinationInput withRun(DestinationInput in, String testRunId) {
        return new DestinationInput(in.name(), in.preset(), in.endpoint(), in.protocol(), in.region(), in.fields(), in.headers(),
                in.enabled(), in.captureContent(), in.environmentIds(), testRunId);
    }

    /** What the wizard does: a (passing) draft test of the same body, then the save with its run id. */
    private String passingRun(UUID destinationId, DestinationInput in) {
        ObservabilityDestinationService.Draft draft = service.draft(projectId, destinationId, in);
        return runs.record(projectId, ConnectionType.OBSERVABILITY_DESTINATION, draft.hash(), true, Set.of());
    }

    private ObservabilityDestinationSummary create(DestinationInput in) {
        return service.create(projectId, withRun(in, passingRun(null, in)), "u");
    }

    private ObservabilityDestinationSummary update(UUID id, DestinationInput in) {
        return service.update(projectId, id, withRun(in, passingRun(id, in)), "u");
    }

    private Map<String, String> plainHeaders(UUID id) {
        Map<String, String> out = new LinkedHashMap<>();
        rows.get(id).getHeaders().forEach((k, v) -> out.put(k, v.substring("enc:".length())));
        return out;
    }

    private static String field(Runnable r) {
        try {
            r.run();
        } catch (InvalidFieldException e) {
            return e.field();
        }
        throw new AssertionError("expected InvalidFieldException");
    }

    private static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void create_requiresAPassingTestRunForTheSamePayload() {
        DestinationInput in = wizard("BT", "braintrust", null, null, map("apiKey", "sk-1", "parent", "demo"));
        assertThatThrownBy(() -> service.create(projectId, in, "u")).isInstanceOf(TestRequiredException.class);
        // A run for a different payload doesn't count.
        String other = passingRun(null, wizard("BT", "braintrust", null, null, map("apiKey", "sk-2", "parent", "demo")));
        assertThatThrownBy(() -> service.create(projectId, withRun(in, other), "u")).isInstanceOf(TestRequiredException.class);
        // A failed run doesn't count.
        String failed = runs.record(projectId, ConnectionType.OBSERVABILITY_DESTINATION,
                service.draft(projectId, null, in).hash(), false, Set.of());
        assertThatThrownBy(() -> service.create(projectId, withRun(in, failed), "u")).isInstanceOf(TestRequiredException.class);
        verify(repository, never()).save(any());

        ObservabilityDestinationSummary s = create(in);
        assertThat(s.lastTest().status()).isEqualTo("PASSED");
        assertThat(s.lastTest().at()).isNotNull();
    }

    @Test
    void create_braintrust_buildsHeadersFromFields_neverReturnsValues_auditsWithOrg_invalidates() {
        ObservabilityDestinationSummary s = create(wizard(" Braintrust ", "BrainTrust", "  ", null,
                map("apiKey", "sk-secret-123", "parent", "support-bot")));

        assertThat(s.name()).isEqualTo("Braintrust");
        assertThat(s.preset()).isEqualTo("braintrust");
        assertThat(s.endpoint()).isEqualTo("https://api.braintrust.dev/otel/v1/traces");
        assertThat(s.protocol()).isEqualTo("http/protobuf");
        assertThat(s.enabled()).isTrue();
        assertThat(s.fields()).containsExactly(Map.entry("parentKind", "project_name"), Map.entry("parent", "support-bot"));
        assertThat(s.secretFieldsSet()).containsExactly("apiKey");
        assertThat(s.environmentIds()).isEmpty();
        assertThat(s.region()).isNull();
        assertThat(s.toString()).doesNotContain("sk-secret-123");
        assertThat(plainHeaders(s.id())).containsExactly(
                Map.entry("Authorization", "Bearer sk-secret-123"), Map.entry("x-bt-parent", "project_name:support-bot"));
        assertThat(rows.get(s.id()).getSettings()).doesNotContainValue("sk-secret-123");

        ArgumentCaptor<JsonNode> after = ArgumentCaptor.forClass(JsonNode.class);
        verify(audit).record(eq(ActorType.USER), eq("u"), eq("observability.destination.create"),
                eq("observability_destination"), eq(s.id()), isNull(), after.capture(), isNull(), isNull(),
                eq(orgId), eq(projectId), isNull());
        assertThat(after.getValue().toString()).doesNotContain("sk-secret").doesNotContain("enc:");
        verify(router).invalidate(projectId);

        ObservabilityDestinationSummary byId = create(wizard("BT2", "braintrust", null, null,
                map("apiKey", "sk-2", "parentKind", "project_id", "parent", "c0ffee")));
        assertThat(plainHeaders(byId.id())).containsEntry("x-bt-parent", "project_id:c0ffee");
    }

    @Test
    void requiredFieldsAndSelectOptions_areValidatedOnCreateAndPresetChange() {
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "braintrust", null, null, map("parent", "p")))))
                .isEqualTo("fields.apiKey");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "braintrust", null, null, map("apiKey", "k")))))
                .isEqualTo("fields.parent");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "braintrust", null, null,
                map("apiKey", "k", "parent", "p", "parentKind", "nope"))))).isEqualTo("fields.parentKind");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "langfuse", null, null, map("publicKey", "pk")))))
                .isEqualTo("fields.secretKey");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "arize", null, null, map("apiKey", "k")))))
                .isEqualTo("fields.spaceId");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "honeycomb", null, null, null)))).isEqualTo("fields.apiKey");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "honeycomb", null, null, map("apiKey", "a\nb")))))
                .isEqualTo("fields.apiKey");
        // Optional-only presets need nothing.
        service.draft(projectId, null, wizard("a", "phoenix", "http://localhost:6006/v1/traces", null, null));
        service.draft(projectId, null, wizard("a", "datadog", null, null, null));

        // Preset change on update starts from empty: the stored Braintrust key doesn't satisfy Honeycomb.
        ObservabilityDestinationSummary bt = create(wizard("BT", "braintrust", null, null, map("apiKey", "k", "parent", "p")));
        assertThat(field(() -> service.update(projectId, bt.id(), wizard(null, "honeycomb", null, null, null), "u")))
                .isEqualTo("fields.apiKey");
    }

    @Test
    void langfuse_basicAuth_region_andPublicKeyOnlyChangeReusesTheStoredSecret() {
        ObservabilityDestinationSummary s = create(wizard("LF", "langfuse", null, "us", map("publicKey", "pk-lf-1", "secretKey", "sk-lf-1")));
        String expected = "Basic " + Base64.getEncoder().encodeToString("pk-lf-1:sk-lf-1".getBytes(StandardCharsets.UTF_8));
        assertThat(expected).isEqualTo("Basic cGstbGYtMTpzay1sZi0x");
        assertThat(plainHeaders(s.id())).containsExactly(
                Map.entry("Authorization", expected), Map.entry("x-langfuse-ingestion-version", "4"));
        assertThat(s.endpoint()).isEqualTo("https://us.cloud.langfuse.com/api/public/otel/v1/traces");
        assertThat(s.region()).isEqualTo("us");
        assertThat(s.fields()).containsExactly(Map.entry("publicKey", "pk-lf-1"));
        assertThat(s.secretFieldsSet()).containsExactly("secretKey");

        // publicKey changes, secretKey absent → the stored secret part is reused.
        ObservabilityDestinationSummary u = update(s.id(), wizard(null, null, null, null, map("publicKey", "pk-lf-2")));
        assertThat(plainHeaders(u.id())).containsEntry("Authorization",
                "Basic " + Base64.getEncoder().encodeToString("pk-lf-2:sk-lf-1".getBytes(StandardCharsets.UTF_8)));
        assertThat(u.fields()).containsEntry("publicKey", "pk-lf-2");

        // Region change without an endpoint moves the endpoint; an explicit endpoint wins over the region.
        assertThat(update(s.id(), wizard(null, null, null, "eu", null)).endpoint())
                .isEqualTo("https://cloud.langfuse.com/api/public/otel/v1/traces");
        assertThat(update(s.id(), wizard(null, null, "https://collector.example.com/v1/traces", "us", null)).endpoint())
                .isEqualTo("https://collector.example.com/v1/traces");
        assertThat(field(() -> service.draft(projectId, s.id(), wizard(null, null, null, "mars", null)))).isEqualTo("region");
        assertThat(field(() -> service.draft(projectId, null, wizard("d", "datadog", null, "us", null)))).isEqualTo("region");
    }

    @Test
    void honeycomb_dataset_region_andSecretKeptOnUpdate() {
        ObservabilityDestinationSummary s = create(wizard("HC", "honeycomb", null, "eu", map("apiKey", "hc-key", "dataset", "bot")));
        assertThat(s.endpoint()).isEqualTo("https://api.eu1.honeycomb.io/v1/traces");
        assertThat(plainHeaders(s.id())).containsExactly(Map.entry("x-honeycomb-team", "hc-key"), Map.entry("x-honeycomb-dataset", "bot"));

        // Same preset, apiKey absent / "" → kept; blank dataset clears its header.
        ObservabilityDestinationSummary u = update(s.id(), wizard(null, "honeycomb", null, null, map("apiKey", "", "dataset", "")));
        assertThat(plainHeaders(u.id())).containsExactly(Map.entry("x-honeycomb-team", "hc-key"));
        assertThat(u.fields()).isEmpty();
        assertThat(u.secretFieldsSet()).containsExactly("apiKey");
        // A new value replaces it.
        update(s.id(), wizard(null, null, null, null, map("apiKey", "hc-key-2")));
        assertThat(plainHeaders(s.id())).containsEntry("x-honeycomb-team", "hc-key-2");
    }

    @Test
    void datadog_llmobsHeaders_andApm() {
        ObservabilityDestinationSummary s = create(wizard("DD", "datadog", "https://otlp.datadoghq.eu/v1/traces", null,
                map("apiKey", "dd-key")));
        assertThat(plainHeaders(s.id())).containsExactly(Map.entry("dd-api-key", "dd-key"),
                Map.entry("dd-otlp-source", "llmobs"), Map.entry("DD-LLMObs-Enabled", "true"));
        assertThat(s.fields()).containsEntry("product", "llmobs");
        update(s.id(), wizard(null, null, null, null, map("product", "apm")));
        assertThat(plainHeaders(s.id())).containsExactly(Map.entry("dd-api-key", "dd-key"));
        assertThat(field(() -> service.draft(projectId, null, wizard("x", "datadog", null, null, map("product", "logs")))))
                .isEqualTo("fields.product");
    }

    @Test
    void update_quickActionsNeedNoTest_connectionChangesDo() {
        ObservabilityDestinationSummary s = create(wizard("HC", "honeycomb", null, null, map("apiKey", "hc-key")));
        UUID id = s.id();
        // enable/disable, capture content, rename, environments: no testRunId needed.
        ObservabilityDestinationSummary u = service.update(projectId, id, new DestinationInput("Renamed", null, null, null, null,
                null, null, false, false, List.of(envStaging), null), "u");
        assertThat(u.enabled()).isFalse();
        assertThat(u.captureContent()).isFalse();
        assertThat(u.name()).isEqualTo("Renamed");
        assertThat(u.environmentIds()).containsExactly(envStaging);
        // Re-sending the same secret is not a change either.
        service.update(projectId, id, wizard(null, "honeycomb", null, null, map("apiKey", "hc-key")), "u");

        // Endpoint, protocol, secret and raw-header changes need one.
        assertThatThrownBy(() -> service.update(projectId, id, wizard(null, null, "https://collector.example.com/v1/traces", null, null), "u"))
                .isInstanceOf(TestRequiredException.class);
        assertThatThrownBy(() -> service.update(projectId, id, new DestinationInput(null, null, null, "grpc", null, null, null,
                null, null, null, null), "u")).isInstanceOf(TestRequiredException.class);
        assertThatThrownBy(() -> service.update(projectId, id, wizard(null, null, null, null, map("apiKey", "other")), "u"))
                .isInstanceOf(TestRequiredException.class);
        assertThatThrownBy(() -> service.update(projectId, id, new DestinationInput(null, null, null, null, null, null, Map.of("X-Extra", "1"),
                null, null, null, null), "u")).isInstanceOf(TestRequiredException.class);
        assertThat(plainHeaders(id)).containsExactly(Map.entry("x-honeycomb-team", "hc-key"));

        // A run of another destination's payload doesn't unlock this one.
        DestinationInput change = wizard(null, null, null, null, map("apiKey", "other"));
        String draftRun = passingRun(null, wizard("x", "honeycomb", null, null, map("apiKey", "other")));
        assertThatThrownBy(() -> service.update(projectId, id, withRun(change, draftRun), "u")).isInstanceOf(TestRequiredException.class);
        assertThat(update(id, change).secretFieldsSet()).containsExactly("apiKey");
        assertThat(plainHeaders(id)).containsExactly(Map.entry("x-honeycomb-team", "other"));
    }

    @Test
    void environmentIds_mustBelongToTheProject_andFlowIntoTheDraftDestination() {
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "otlp", null, null, null, null, null,
                null, null, List.of(UUID.randomUUID()), null)))).isEqualTo("environmentIds");
        ObservabilityDestinationService.Draft draft = service.draft(projectId, null, new DestinationInput("a", "otlp",
                null, null, null, null, null, null, null, List.of(envMain, envMain), null));
        assertThat(draft.destination().environmentIds()).containsExactly(envMain);
        assertThat(draft.effective().environmentIds()).containsExactly(envMain);
    }

    @Test
    void ssrf_privateRejectedUnlessAllowed_metadataAlways_onSaveAndDraft() {
        DestinationInput local = wizard("a", "otlp", "http://localhost:4318/v1/traces", null, null);
        assertThat(field(() -> strictService.draft(projectId, null, local))).isEqualTo("endpoint");
        assertThat(field(() -> strictService.create(projectId, local, "u"))).isEqualTo("endpoint");
        // Default OTLP endpoint is localhost too.
        assertThat(field(() -> strictService.draft(projectId, null, wizard("a", "otlp", null, null, null)))).isEqualTo("endpoint");
        service.draft(projectId, null, local);
        for (String metadata : List.of("http://metadata.internal/v1/traces", "http://169.254.169.254/latest")) {
            DestinationInput in = wizard("a", "otlp", metadata, null, null);
            assertThat(field(() -> service.draft(projectId, null, in))).isEqualTo("endpoint");
            assertThat(field(() -> service.create(projectId, in, "u"))).isEqualTo("endpoint");
        }
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "otlp", "ftp://collector.example.com", null, null))))
                .isEqualTo("endpoint");

        // Draft tests re-check a stored endpoint even when the body keeps it.
        ObservabilityDestinationSummary s = create(local);
        assertThat(field(() -> strictService.draft(projectId, s.id(), wizard(null, null, null, null, null)))).isEqualTo("endpoint");
        // ... but a quick-action save doesn't (the router re-checks at export time anyway).
        strictService.update(projectId, s.id(), new DestinationInput(null, null, null, null, null, null, null, false, null, null, null), "u");
        assertThat(field(() -> strictService.update(projectId, s.id(),
                wizard(null, null, "http://169.254.169.254/v1/traces", null, null), "u"))).isEqualTo("endpoint");
    }

    @Test
    void create_v91Validation_reportsTheRightField() {
        assertThat(field(() -> service.create(projectId, wizard(" ", "otlp", null, null, null), "u"))).isEqualTo("name");
        assertThat(field(() -> service.create(projectId, wizard("x".repeat(129), "otlp", null, null, null), "u"))).isEqualTo("name");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", "nope", null, null, null)))).isEqualTo("preset");
        assertThat(field(() -> service.draft(projectId, null, wizard("a", null, null, null, null)))).isEqualTo("preset");
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "otlp", null, "thrift", null, null, null, null, null, null, null))))
                .isEqualTo("protocol");
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "langfuse", null, "grpc", null, null, null, null, null, null, null))))
                .isEqualTo("protocol");
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "otlp", null, null, null, null, Map.of("Bad Name", "v"), null, null, null, null))))
                .isEqualTo("headers");
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "otlp", null, null, null, null,
                Map.of("X-Key", "a\r\nInjected: 1"), null, null, null, null)))).isEqualTo("headers.X-Key");
        Map<String, String> many = new HashMap<>();
        for (int i = 0; i < 21; i++) {
            many.put("X-H" + i, "v");
        }
        assertThat(field(() -> service.draft(projectId, null, new DestinationInput("a", "otlp", null, null, null, null, many, null, null, null, null))))
                .isEqualTo("headers");
        when(repository.existsByProjectIdAndName(projectId, "Taken")).thenReturn(true);
        assertThat(field(() -> service.create(projectId, wizard("Taken", "otlp", null, null, null), "u"))).isEqualTo("name");
        verify(repository, never()).save(any());
    }

    @Test
    void otlp_rawHeaderPatchSemantics_onUpdate() {
        ObservabilityDestinationSummary s = create(new DestinationInput("G", "otlp", "https://collector.example.com/v1/traces", null, null, null,
                map("Authorization", "Bearer old", "X-Keep", "keep", "X-Drop", "drop"), null, null, null, null));
        Map<String, String> patch = new LinkedHashMap<>();
        patch.put("authorization", "Bearer new");
        patch.put("X-Drop", "");
        patch.put("X-New", "fresh");
        ObservabilityDestinationSummary u = update(s.id(), new DestinationInput(null, null, null, null, null, null, patch, null, null, null, null));
        assertThat(plainHeaders(s.id())).containsOnly(
                Map.entry("X-Keep", "keep"), Map.entry("authorization", "Bearer new"), Map.entry("X-New", "fresh"));
        assertThat(u.headers()).allMatch(ObservabilityDestinationSummary.HeaderState::set);
        verify(audit, org.mockito.Mockito.times(1)).record(eq(ActorType.USER), eq("u"), eq("observability.destination.update"),
                anyString(), eq(s.id()), any(), any(), isNull(), isNull(), eq(orgId), eq(projectId), isNull());
    }

    @Test
    void phoenixAndArize_projectNameOverridesTheResourceAttribute() {
        ObservabilityDestinationService.Draft dflt = service.draft(projectId, null,
                wizard("p", "phoenix", "http://localhost:6006/v1/traces", null, null));
        assertThat(dflt.destination().resourceAttributes()).containsEntry("openinference.project.name", "Support bot");
        assertThat(dflt.destination().headers()).isEmpty();
        ObservabilityDestinationService.Draft named = service.draft(projectId, null,
                wizard("p", "phoenix", "http://localhost:6006/v1/traces", null, map("projectName", "triage", "apiKey", "px")));
        assertThat(named.destination().resourceAttributes()).containsEntry("openinference.project.name", "triage");
        assertThat(named.destination().headers()).containsEntry("Authorization", "Bearer px").containsEntry("x-project-name", "triage");
        assertThat(named.hash()).isNotEqualTo(dflt.hash());

        ObservabilityDestination arize = service.draft(projectId, null,
                wizard("a", "arize", null, null, map("spaceId", "sp", "apiKey", "ak", "projectName", "bot-prod"))).destination();
        assertThat(arize.headers()).containsOnly(Map.entry("space_id", "sp"), Map.entry("api_key", "ak"));
        assertThat(arize.resourceAttributes()).containsEntry("openinference.project.name", "bot-prod");
    }

    @Test
    void legacyV91Row_quickActionKeepsHeaders_andFieldsAreRecoveredFromThem() {
        UUID id = UUID.randomUUID();
        Map<String, String> stored = new LinkedHashMap<>();
        stored.put("Authorization", "enc:Bearer old");
        stored.put("x-bt-parent", "enc:project_name:demo");
        ObservabilityDestinationEntity entity = ObservabilityDestinationEntity.builder()
                .id(id).projectId(projectId).name("BT").preset("braintrust")
                .endpoint("https://api.braintrust.dev/otel/v1/traces").protocol("http/protobuf")
                .headers(stored).enabled(true).captureContent(true)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        rows.put(id, entity);
        assertThat(service.get(projectId, id).secretFieldsSet()).containsExactly("apiKey");
        assertThat(service.get(projectId, id).lastTest()).isNull();

        ObservabilityDestinationSummary s = service.update(projectId, id, new DestinationInput(null, null, null, null, null, null, null, false, null, null, null), "u");
        assertThat(s.enabled()).isFalse();
        assertThat(plainHeaders(id)).containsExactly(Map.entry("Authorization", "Bearer old"), Map.entry("x-bt-parent", "project_name:demo"));
        assertThat(s.fields()).containsEntry("parent", "demo");

        // Changing only the parent keeps the recovered key.
        update(id, wizard(null, null, null, null, map("parent", "other")));
        assertThat(plainHeaders(id)).containsExactly(Map.entry("Authorization", "Bearer old"), Map.entry("x-bt-parent", "project_name:other"));
    }

    @Test
    void update_presetChangeRevalidatesProtocol_andOtherProjectIs404() {
        UUID id = UUID.randomUUID();
        rows.put(id, ObservabilityDestinationEntity.builder()
                .id(id).projectId(projectId).name("G").preset("otlp")
                .endpoint("http://localhost:4317").protocol("grpc")
                .headers(new LinkedHashMap<>()).enabled(true).captureContent(true)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build());
        assertThat(field(() -> service.update(projectId, id, wizard(null, "langfuse", null, null,
                map("publicKey", "pk", "secretKey", "sk")), "u"))).isEqualTo("protocol");
        assertThatThrownBy(() -> service.get(UUID.randomUUID(), id)).isInstanceOf(java.util.NoSuchElementException.class);
    }

    @Test
    void presets_listEverything_withWizardMetadata() {
        assertThat(service.presets()).extracting(ObservabilityPresetView::id)
                .containsExactly("braintrust", "phoenix", "arize", "langfuse", "honeycomb", "datadog", "otlp");
        ObservabilityPresetView langfuse = service.presets().stream().filter(p -> p.id().equals("langfuse")).findFirst().orElseThrow();
        assertThat(langfuse.supportedProtocols()).containsExactly("http/protobuf");
        assertThat(langfuse.headers()).extracting(ObservabilityPresetView.HeaderHint::name).contains("Authorization");
        assertThat(langfuse.tagline()).isNotBlank();
        assertThat(langfuse.regions()).extracting(ObservabilityPresetView.RegionView::id).containsExactly("eu", "us");
        assertThat(langfuse.fields()).extracting(ObservabilityPresetView.FieldView::key).containsExactly("publicKey", "secretKey");
        assertThat(langfuse.fields().get(1).kind()).isEqualTo("secret");
        assertThat(langfuse.freeHeaders()).isFalse();
        ObservabilityPresetView honeycomb = service.presets().stream().filter(p -> p.id().equals("honeycomb")).findFirst().orElseThrow();
        assertThat(honeycomb.regions()).extracting(ObservabilityPresetView.RegionView::endpoint)
                .containsExactly("https://api.honeycomb.io/v1/traces", "https://api.eu1.honeycomb.io/v1/traces");
        ObservabilityPresetView braintrust = service.presets().get(0);
        ObservabilityPresetView.FieldView parentKind = braintrust.fields().get(1);
        assertThat(parentKind.kind()).isEqualTo("select");
        assertThat(parentKind.options()).extracting(ObservabilityPresetView.OptionView::value).containsExactly("project_name", "project_id");
        assertThat(parentKind.defaultValue()).isEqualTo("project_name");
        ObservabilityPresetView otlp = service.presets().get(6);
        assertThat(otlp.freeHeaders()).isTrue();
        assertThat(otlp.fields()).isEmpty();
        assertThat(service.presets().stream().filter(p -> p.id().equals("datadog")).findFirst().orElseThrow().regions()).isEmpty();
    }
}
