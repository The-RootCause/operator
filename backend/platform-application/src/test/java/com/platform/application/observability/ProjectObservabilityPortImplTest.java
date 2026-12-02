package com.platform.application.observability;

import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ObservabilityDestinationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProjectObservabilityPortImplTest {

    private final UUID projectId = UUID.randomUUID();
    private ObservabilityDestinationRepository repository;
    private EnvironmentRepository environments;
    private ProjectRepository projects;

    @BeforeEach
    void setUp() {
        repository = mock(ObservabilityDestinationRepository.class);
        environments = mock(EnvironmentRepository.class);
        projects = mock(ProjectRepository.class);
        ProjectEntity project = new ProjectEntity();
        project.setId(projectId);
        project.setName("Support bot");
        project.setSlug("support-bot");
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
    }

    private ProjectObservabilityPortImpl port(boolean allowPrivate) {
        return new ProjectObservabilityPortImpl(repository, projects, environments,
                ObservabilityTestSupport.policy(allowPrivate), ObservabilityTestSupport.fakeCipher());
    }

    private ObservabilityDestinationEntity row(String name, String preset, String endpoint, String protocol, Map<String, String> headers) {
        return ObservabilityDestinationEntity.builder().id(UUID.randomUUID()).projectId(projectId).name(name).preset(preset)
                .endpoint(endpoint).protocol(protocol).headers(headers).enabled(true).captureContent(!name.equals("phoenix"))
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    @Test
    void enabledDestinations_decrypt_addProjectName_forPhoenix_andSkipRowsFailingPolicyOrDecryption() {
        ObservabilityDestinationEntity bt = row("bt", "braintrust", "https://api.braintrust.dev/otel/v1/traces", "http/protobuf",
                Map.of("Authorization", "enc:Bearer sk-1"));
        ObservabilityDestinationEntity phoenix = row("phoenix", "phoenix", "http://localhost:6006/v1/traces", "http/protobuf", Map.of());
        ObservabilityDestinationEntity metadata = row("meta", "otlp", "http://metadata.internal/v1/traces", "http/protobuf", Map.of());
        ObservabilityDestinationEntity broken = row("broken", "otlp", "https://collector.example.com:4317", "grpc",
                Map.of("X-Key", "garbage"));
        when(repository.findByProjectIdAndEnabledTrueOrderByCreatedAtAsc(projectId)).thenReturn(List.of(bt, phoenix, metadata, broken));

        List<ObservabilityDestination> lax = port(true).enabledDestinations(projectId);
        assertThat(lax).extracting(ObservabilityDestination::name).containsExactly("bt", "phoenix");
        assertThat(lax.get(0).headers()).containsEntry("Authorization", "Bearer sk-1");
        assertThat(lax.get(0).resourceAttributes()).isEmpty();
        assertThat(lax.get(0).protocol()).isEqualTo(OtlpProtocol.HTTP_PROTOBUF);
        assertThat(lax.get(1).resourceAttributes()).containsEntry("openinference.project.name", "Support bot");
        assertThat(lax.get(1).captureContent()).isFalse();

        // Without the private flag the localhost Phoenix row is dropped too.
        assertThat(port(false).enabledDestinations(projectId)).extracting(ObservabilityDestination::name).containsExactly("bt");
    }

    @Test
    void environmentIdsAndProjectNameSettingFlowIntoTheDestination() {
        UUID env = UUID.randomUUID();
        ObservabilityDestinationEntity arize = row("arize", "arize", "https://otlp.arize.com/v1/traces", "http/protobuf",
                Map.of("space_id", "enc:sp", "api_key", "enc:ak"));
        arize.setSettings(new java.util.LinkedHashMap<>(Map.of("spaceId", "sp", "projectName", "bot-prod")));
        arize.setEnvironmentIds(new java.util.ArrayList<>(List.of(env.toString(), "not-a-uuid")));
        ObservabilityDestinationEntity otlp = row("otlp", "otlp", "https://collector.example.com/v1/traces", "http/protobuf", Map.of());
        when(repository.findByProjectIdAndEnabledTrueOrderByCreatedAtAsc(projectId)).thenReturn(List.of(arize, otlp));

        List<ObservabilityDestination> result = port(false).enabledDestinations(projectId);
        assertThat(result.get(0).resourceAttributes()).containsEntry("openinference.project.name", "bot-prod");
        assertThat(result.get(0).environmentIds()).containsExactly(env);
        assertThat(result.get(0).acceptsEnvironment(env.toString())).isTrue();
        assertThat(result.get(0).acceptsEnvironment(UUID.randomUUID().toString())).isFalse();
        assertThat(result.get(0).acceptsEnvironment(null)).isFalse();
        assertThat(result.get(1).environmentIds()).isEmpty();
        assertThat(result.get(1).acceptsEnvironment(null)).isTrue();
    }

    @Test
    void projectIdForEnvironment_andAny() {
        UUID envId = UUID.randomUUID();
        EnvironmentEntity env = mock(EnvironmentEntity.class);
        when(env.getProjectId()).thenReturn(projectId);
        when(environments.findById(envId)).thenReturn(Optional.of(env));
        assertThat(port(true).projectIdForEnvironment(envId)).contains(projectId);
        assertThat(port(true).projectIdForEnvironment(UUID.randomUUID())).isEmpty();
        assertThat(port(true).projectIdForEnvironment(null)).isEmpty();
        assertThat(port(true).enabledDestinations(UUID.randomUUID())).isEmpty();
        when(repository.existsByEnabledTrue()).thenReturn(true);
        assertThat(port(true).anyEnabledDestinations()).isTrue();
    }
}
