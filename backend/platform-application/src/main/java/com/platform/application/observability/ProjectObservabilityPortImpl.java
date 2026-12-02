package com.platform.application.observability;

import com.platform.application.crypto.AesGcmCipher;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ObservabilityPreset;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.platform.langchain4j.observability.export.ProjectObservabilityPort;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ObservabilityDestinationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Postgres-backed {@link ProjectObservabilityPort}: a project's enabled
 * {@code observability_destinations} with decrypted headers. Every endpoint is re-checked against
 * {@link ObservabilityEndpointUrlPolicy} (DNS may have changed, or the server's private-target flag
 * was turned off since the row was saved); a row that fails — or whose headers can't be decrypted —
 * is omitted with a warning that never includes header values. Phoenix / Arize get the
 * {@code openinference.project.name} resource attribute (the {@code projectName} field, else the
 * platform project's name); {@code environment_ids} restricts what the router sends.
 */
@Component
public class ProjectObservabilityPortImpl implements ProjectObservabilityPort {

    private static final Logger log = LoggerFactory.getLogger(ProjectObservabilityPortImpl.class);
    static final String PROJECT_NAME_RESOURCE = ObservabilityPresetFields.PROJECT_NAME_RESOURCE;

    private final ObservabilityDestinationRepository repository;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;
    private final ObservabilityEndpointUrlPolicy urlPolicy;
    private final AesGcmCipher cipher;

    public ProjectObservabilityPortImpl(ObservabilityDestinationRepository repository, ProjectRepository projectRepository,
                                        EnvironmentRepository environmentRepository, ObservabilityEndpointUrlPolicy urlPolicy,
                                        AesGcmCipher cipher) {
        this.repository = repository;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
        this.urlPolicy = urlPolicy;
        this.cipher = cipher;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> projectIdForEnvironment(UUID environmentId) {
        if (environmentId == null) {
            return Optional.empty();
        }
        return environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ObservabilityDestination> enabledDestinations(UUID projectId) {
        if (projectId == null) {
            return List.of();
        }
        List<ObservabilityDestinationEntity> rows = repository.findByProjectIdAndEnabledTrueOrderByCreatedAtAsc(projectId);
        if (rows.isEmpty()) {
            return List.of();
        }
        ProjectEntity project = projectRepository.findById(projectId).orElse(null);
        List<ObservabilityDestination> result = new ArrayList<>(rows.size());
        for (ObservabilityDestinationEntity row : rows) {
            try {
                urlPolicy.validateForSave(row.getEndpoint());
            } catch (RuntimeException e) {
                log.warn("Skipping observability destination {} ({}) of project {}: endpoint no longer allowed: {}",
                        row.getId(), row.getName(), projectId, e.getMessage());
                continue;
            }
            try {
                result.add(toDestination(row, project));
            } catch (RuntimeException e) {
                log.warn("Skipping observability destination {} ({}) of project {}: {}", row.getId(), row.getName(),
                        projectId, e.getClass().getSimpleName());
            }
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean anyEnabledDestinations() {
        return repository.existsByEnabledTrue();
    }

    /**
     * The decrypted runtime form of a row (no URL-policy check — callers do that).
     *
     * @throws RuntimeException when a header value can't be decrypted (message never carries values)
     */
    ObservabilityDestination toDestination(ObservabilityDestinationEntity row, ProjectEntity project) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (row.getHeaders() != null) {
            for (Map.Entry<String, String> e : row.getHeaders().entrySet()) {
                try {
                    headers.put(e.getKey(), cipher.decryptFromBase64(e.getValue()));
                } catch (RuntimeException ex) {
                    throw new IllegalStateException("header " + e.getKey() + " could not be decrypted");
                }
            }
        }
        ObservabilityPreset preset = ObservabilityPreset.find(row.getPreset()).orElse(null);
        Map<String, String> resource = ObservabilityPresetFields.resourceAttributes(preset, row.getSettings(),
                ObservabilityDestinationService.projectName(project));
        OtlpProtocol protocol;
        try {
            protocol = OtlpProtocol.parse(row.getProtocol());
        } catch (IllegalArgumentException e) {
            protocol = OtlpProtocol.HTTP_PROTOBUF;
        }
        return new ObservabilityDestination(row.getId(), row.getProjectId(), row.getName(), row.getPreset(), row.getEndpoint(),
                protocol, headers, row.isCaptureContent(), resource,
                Set.copyOf(ObservabilityDestinationService.parseEnvironmentIds(row.getEnvironmentIds())));
    }
}
