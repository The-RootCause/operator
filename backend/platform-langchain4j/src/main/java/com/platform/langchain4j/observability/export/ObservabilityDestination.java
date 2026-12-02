package com.platform.langchain4j.observability.export;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One resolved OTLP export target: either a global exporter from
 * {@code platform.observability.exporters[n]} or a per-project row of
 * {@code observability_destinations} (decrypted by {@code platform-application}'s
 * {@link ProjectObservabilityPort} implementation, never persisted or logged in this form).
 *
 * @param id                 stable id (a destination row id; a random/derived id for global ones)
 * @param projectId          owning project, {@code null} for a global exporter
 * @param name               display name (logs, test results)
 * @param preset             {@link ObservabilityPreset#id()}, informational only at this layer
 * @param endpoint           full OTLP traces URL (http/protobuf: {@code .../v1/traces};
 *                           grpc: {@code scheme://host:port})
 * @param protocol           {@link OtlpProtocol}
 * @param headers            plaintext header values (auth). Never exported as span data.
 * @param captureContent     {@code false} strips message/input/output/document bodies before export
 * @param resourceAttributes extra resource attributes for this destination only (e.g.
 *                           {@code openinference.project.name} for Phoenix / Arize)
 * @param environmentIds     environments whose spans this destination receives (matched against the
 *                           span's {@code platform.environment_id}); empty = every environment
 */
public record ObservabilityDestination(
        UUID id,
        UUID projectId,
        String name,
        String preset,
        String endpoint,
        OtlpProtocol protocol,
        Map<String, String> headers,
        boolean captureContent,
        Map<String, String> resourceAttributes,
        Set<UUID> environmentIds) {

    /** Unrestricted destination (every environment). */
    public ObservabilityDestination(UUID id, UUID projectId, String name, String preset, String endpoint, OtlpProtocol protocol,
                                    Map<String, String> headers, boolean captureContent, Map<String, String> resourceAttributes) {
        this(id, projectId, name, preset, endpoint, protocol, headers, captureContent, resourceAttributes, Set.of());
    }

    public ObservabilityDestination {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(endpoint, "endpoint");
        protocol = protocol == null ? OtlpProtocol.HTTP_PROTOBUF : protocol;
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        resourceAttributes = resourceAttributes == null ? Map.of() : Map.copyOf(resourceAttributes);
        name = name == null ? "" : name;
        environmentIds = environmentIds == null ? Set.of() : Set.copyOf(environmentIds);
    }

    /**
     * Whether a span from {@code environmentId} goes to this destination: always when unrestricted;
     * a restricted destination skips spans without (or with an unparsable) environment id.
     */
    public boolean acceptsEnvironment(String environmentId) {
        if (environmentIds.isEmpty()) {
            return true;
        }
        if (environmentId == null || environmentId.isBlank()) {
            return false;
        }
        try {
            return environmentIds.contains(UUID.fromString(environmentId.trim()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Never print header values. */
    @Override
    public String toString() {
        return "ObservabilityDestination[id=" + id + ", projectId=" + projectId + ", name=" + name + ", preset=" + preset
                + ", endpoint=" + endpoint + ", protocol=" + protocol.wireName() + ", headers=" + headers.keySet()
                + ", captureContent=" + captureContent + ", environmentIds=" + environmentIds + "]";
    }
}
