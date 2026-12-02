package com.platform.application.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRequiredException;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.observability.ObservabilityPresetFields.Field;
import com.platform.application.observability.ObservabilityPresetFields.Spec;
import com.platform.application.validation.InvalidFieldException;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ObservabilityPreset;
import com.platform.langchain4j.observability.export.OtlpProtocol;
import com.platform.langchain4j.observability.export.ProjectDestinationRouter;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ObservabilityDestinationEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ObservabilityDestinationRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * CRUD for per-project OTLP trace destinations ({@code observability_destinations}), with the
 * wizard semantics of docs/integrations-contract.md §6.
 *
 * <ul>
 *   <li>{@code preset} must be a known {@link ObservabilityPreset} id (400 {@code preset}).
 *       {@code region} must be one of the preset's regions (400 {@code region}). Endpoint: an
 *       explicit non-blank {@code endpoint} wins, else the region's, else the preset default; it
 *       must pass {@link ObservabilityEndpointUrlPolicy} (400 {@code endpoint}).</li>
 *   <li>{@code protocol} is {@code http/protobuf} or {@code grpc}; Langfuse and Datadog only accept
 *       http/protobuf (400 {@code protocol}).</li>
 *   <li>{@code fields} are the preset's labelled credential fields ({@link ObservabilityPresetFields});
 *       the server builds the vendor headers from them. On create or a preset change every required
 *       field is needed (400 {@code fields.<key>}); an absent/empty secret keeps the stored one
 *       (recovered from its stored header).</li>
 *   <li>{@code headers} is the V9_1 raw patch (accepted for every preset; built headers win). Header
 *       values are AES-GCM encrypted ({@link AesGcmCipher}) and never returned.</li>
 *   <li>Test gate: create needs a passing {@link TestRunRegistry} run; update only when the effective
 *       connection (preset, endpoint, protocol, headers, resource attributes) changes (409
 *       {@code test_required}).</li>
 * </ul>
 * Every write is audited with the project's organization id (never with header values) and drops
 * the {@link ProjectDestinationRouter}'s cache for the project after commit.
 */
@Service
public class ObservabilityDestinationService {

    public static final int MAX_NAME_LENGTH = 128;
    public static final int MAX_HEADERS = 20;
    public static final int MAX_HEADER_NAME_LENGTH = 128;
    public static final int MAX_HEADER_VALUE_BYTES = 4096;
    static final int MAX_TEST_MESSAGE_CHARS = 1000;
    public static final String TEST_PASSED = "PASSED";
    public static final String TEST_FAILED = "FAILED";

    /** Create/update/draft-test input; {@code null} fields on update keep the stored value. */
    public record DestinationInput(String name, String preset, String endpoint, String protocol, String region,
                                   Map<String, String> fields, Map<String, String> headers, Boolean enabled,
                                   Boolean captureContent, List<UUID> environmentIds, String testRunId) {

        static final DestinationInput EMPTY = new DestinationInput(null, null, null, null, null, null, null, null, null, null, null);
    }

    /** The effective connection a body describes (plaintext headers; never logged or returned). */
    record Effective(ObservabilityPreset preset, String endpoint, OtlpProtocol protocol, String region,
                     Map<String, String> settings, Map<String, String> headers, Map<String, String> resourceAttributes,
                     List<UUID> environmentIds) {
        @Override
        public String toString() {
            return "Effective[preset=" + preset.id() + ", endpoint=" + endpoint + ", headers=" + headers.keySet() + "]";
        }
    }

    /** A draft-test target: the runtime destination plus the hash a later save must match. */
    record Draft(ObservabilityDestination destination, Effective effective, String hash) {
    }

    private final ObservabilityDestinationRepository repository;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;
    private final ObservabilityEndpointUrlPolicy urlPolicy;
    private final AesGcmCipher cipher;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<ProjectDestinationRouter> router;
    private final TestRunRegistry testRuns;

    public ObservabilityDestinationService(ObservabilityDestinationRepository repository, ProjectRepository projectRepository,
                                           EnvironmentRepository environmentRepository,
                                           ObservabilityEndpointUrlPolicy urlPolicy, AesGcmCipher cipher,
                                           AuditService auditService, ObjectMapper objectMapper,
                                           ObjectProvider<ProjectDestinationRouter> router, TestRunRegistry testRuns) {
        this.repository = repository;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
        this.urlPolicy = urlPolicy;
        this.cipher = cipher;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.router = router;
        this.testRuns = testRuns;
    }

    /** Every known preset, in declaration order. */
    public List<ObservabilityPresetView> presets() {
        return Arrays.stream(ObservabilityPreset.values()).map(ObservabilityDestinationService::toView).toList();
    }

    @Transactional(readOnly = true)
    public List<ObservabilityDestinationSummary> list(UUID projectId) {
        return repository.findByProjectIdOrderByCreatedAtAsc(projectId).stream().map(ObservabilityDestinationService::toSummary).toList();
    }

    @Transactional(readOnly = true)
    public ObservabilityDestinationSummary get(UUID projectId, UUID id) {
        return toSummary(require(projectId, id));
    }

    @Transactional
    public ObservabilityDestinationSummary create(UUID projectId, DestinationInput input, String actor) {
        ProjectEntity project = project(projectId);
        String name = requireName(input.name());
        if (repository.existsByProjectIdAndName(projectId, name)) {
            throw new InvalidFieldException("name", "A destination named \"" + name + "\" already exists in this project.");
        }
        Effective effective = resolve(projectId, project, null, input, false);
        testRuns.requirePassing(projectId, ConnectionType.OBSERVABILITY_DESTINATION, input.testRunId(), connectionHash(null, effective));
        Instant now = Instant.now();
        ObservabilityDestinationEntity entity = ObservabilityDestinationEntity.builder()
                .projectId(projectId)
                .name(name)
                .enabled(input.enabled() == null || input.enabled())
                .captureContent(input.captureContent() == null || input.captureContent())
                .createdAt(now)
                .updatedAt(now)
                .build();
        apply(entity, effective, Map.of());
        markPassed(entity, now);
        entity = repository.save(entity);
        ObservabilityDestinationSummary summary = toSummary(entity);
        audit(actor, "observability.destination.create", entity.getId(), null, objectMapper.valueToTree(summary), project);
        invalidateAfterCommit(projectId);
        return summary;
    }

    @Transactional
    public ObservabilityDestinationSummary update(UUID projectId, UUID id, DestinationInput input, String actor) {
        ObservabilityDestinationEntity entity = require(projectId, id);
        ProjectEntity project = project(projectId);
        JsonNode before = objectMapper.valueToTree(toSummary(entity));
        if (input.name() != null) {
            String name = requireName(input.name());
            if (!name.equals(entity.getName()) && repository.existsByProjectIdAndName(projectId, name)) {
                throw new InvalidFieldException("name", "A destination named \"" + name + "\" already exists in this project.");
            }
            entity.setName(name);
        }
        Map<String, String> storedPlain = decryptAll(entity.getHeaders());
        Effective stored = resolve(projectId, project, entity, DestinationInput.EMPTY, false);
        Effective effective = resolve(projectId, project, entity, input, false);
        String hash = connectionHash(id, effective);
        boolean passed = false;
        if (!hash.equals(connectionHash(id, stored))) {
            testRuns.requirePassing(projectId, ConnectionType.OBSERVABILITY_DESTINATION, input.testRunId(), hash);
            passed = true;
        } else if (input.testRunId() != null && !input.testRunId().isBlank()) {
            try {
                testRuns.requirePassing(projectId, ConnectionType.OBSERVABILITY_DESTINATION, input.testRunId(), hash);
                passed = true;
            } catch (TestRequiredException ignored) {
                // Not needed for this change; a stale run just doesn't update lastTest.
            }
        }
        apply(entity, effective, storedPlain);
        if (input.enabled() != null) {
            entity.setEnabled(input.enabled());
        }
        if (input.captureContent() != null) {
            entity.setCaptureContent(input.captureContent());
        }
        Instant now = Instant.now();
        if (passed) {
            markPassed(entity, now);
        }
        entity.setUpdatedAt(now);
        ObservabilityDestinationSummary summary = toSummary(repository.save(entity));
        audit(actor, "observability.destination.update", id, before, objectMapper.valueToTree(summary), project);
        invalidateAfterCommit(projectId);
        return summary;
    }

    @Transactional
    public void delete(UUID projectId, UUID id, String actor) {
        ObservabilityDestinationEntity entity = require(projectId, id);
        JsonNode before = objectMapper.valueToTree(toSummary(entity));
        repository.delete(entity);
        audit(actor, "observability.destination.delete", id, before, null, project(projectId));
        invalidateAfterCommit(projectId);
    }

    /**
     * The draft-test target for a body: with {@code destinationId}, starting from that row's stored
     * headers and settings. Validation (including the endpoint's SSRF policy, always re-checked
     * here) throws {@link InvalidFieldException}.
     */
    @Transactional(readOnly = true)
    Draft draft(UUID projectId, UUID destinationId, DestinationInput input) {
        ProjectEntity project = project(projectId);
        ObservabilityDestinationEntity existing = destinationId == null ? null : require(projectId, destinationId);
        Effective effective = resolve(projectId, project, existing, input, true);
        String name = input.name() != null && !input.name().isBlank() ? input.name().trim()
                : existing != null ? existing.getName() : "draft";
        ObservabilityDestination destination = new ObservabilityDestination(
                destinationId != null ? destinationId : UUID.randomUUID(), projectId, name, effective.preset().id(),
                effective.endpoint(), effective.protocol(), effective.headers(), true, effective.resourceAttributes(),
                Set.copyOf(effective.environmentIds()));
        return new Draft(destination, effective, connectionHash(destinationId, effective));
    }

    /** Records a saved-destination test outcome on the row ({@code last_test_*}). */
    @Transactional
    void recordLastTest(UUID projectId, UUID id, boolean ok, Integer httpStatus, String message) {
        ObservabilityDestinationEntity entity = require(projectId, id);
        entity.setLastTestStatus(ok ? TEST_PASSED : TEST_FAILED);
        entity.setLastTestAt(Instant.now());
        entity.setLastTestHttpStatus(httpStatus);
        entity.setLastTestMessage(message == null ? null
                : message.length() > MAX_TEST_MESSAGE_CHARS ? message.substring(0, MAX_TEST_MESSAGE_CHARS) + "…" : message);
        repository.save(entity);
    }

    /** Audits a test-span call (result metadata only). */
    void auditTest(UUID projectId, UUID id, String actor, Map<String, Object> result) {
        audit(actor, "observability.destination.test", id, null, objectMapper.valueToTree(result), project(projectId));
    }

    ObservabilityDestinationEntity require(UUID projectId, UUID id) {
        return repository.findById(id)
                .filter(entity -> entity.getProjectId().equals(projectId))
                .orElseThrow(() -> new NoSuchElementException("Observability destination not found: " + id));
    }

    ProjectEntity project(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NoSuchElementException("Project not found: " + projectId));
    }

    private void audit(String actor, String action, UUID id, JsonNode before, JsonNode after, ProjectEntity project) {
        // Organization id resolved from the project (audit_log.organization_id is NOT NULL).
        auditService.record(ActorType.USER, actor, action, "observability_destination", id, before, after,
                null, null, project.getOrganizationId(), project.getId(), null);
    }

    private void invalidateAfterCommit(UUID projectId) {
        Runnable invalidate = () -> {
            ProjectDestinationRouter r = router.getIfAvailable();
            if (r != null) {
                r.invalidate(projectId);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidate.run();
                }
            });
        } else {
            invalidate.run();
        }
    }

    // --- effective connection --------------------------------------------------------------------

    /**
     * Resolves {@code input} over {@code existing} (null on create). {@code alwaysValidateEndpoint}
     * re-checks a kept stored endpoint too (draft tests); saves only check an endpoint that changed.
     */
    Effective resolve(UUID projectId, ProjectEntity project, ObservabilityDestinationEntity existing, DestinationInput input,
                      boolean alwaysValidateEndpoint) {
        ObservabilityPreset preset = input.preset() != null || existing == null
                ? requirePreset(input.preset())
                : ObservabilityPreset.find(existing.getPreset()).orElse(ObservabilityPreset.OTLP);
        boolean fresh = existing == null || !preset.id().equals(existing.getPreset());
        Spec spec = ObservabilityPresetFields.spec(preset);
        Map<String, String> baseSettings = fresh || existing.getSettings() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(existing.getSettings());
        Map<String, String> headers = fresh ? new LinkedHashMap<>() : decryptAll(existing.getHeaders());

        // Region.
        String region = baseSettings.get(ObservabilityPresetFields.REGION_KEY);
        if (region != null && spec.region(region).isEmpty()) {
            region = null;
        }
        boolean regionChanged = false;
        if (input.region() != null) {
            String wanted = input.region().trim().toLowerCase(Locale.ROOT);
            String next = null;
            if (!wanted.isEmpty()) {
                next = spec.region(wanted).map(ObservabilityPresetFields.Region::id).orElseThrow(() -> new InvalidFieldException("region",
                        spec.regions().isEmpty() ? preset.label() + " has no regions; enter the endpoint instead."
                                : "Choose one of: " + spec.regions().stream().map(ObservabilityPresetFields.Region::id)
                                .collect(Collectors.joining(", ")) + "."));
            }
            regionChanged = !Objects.equals(next, region);
            region = next;
        }

        // Endpoint.
        String endpoint;
        boolean validate = true;
        if (input.endpoint() != null && !input.endpoint().isBlank()) {
            endpoint = input.endpoint().trim();
        } else if (!fresh && input.endpoint() == null && !regionChanged) {
            endpoint = existing.getEndpoint();
            validate = alwaysValidateEndpoint;
        } else {
            String r = region;
            endpoint = r == null ? preset.defaultEndpoint()
                    : spec.region(r).map(ObservabilityPresetFields.Region::endpoint).orElse(preset.defaultEndpoint());
        }
        if (validate) {
            endpoint = urlPolicy.validateForSave(endpoint);
        }

        // Protocol.
        OtlpProtocol protocol = input.protocol() != null
                ? resolveProtocol(input.protocol(), preset)
                : existing != null ? requireSupported(parseStoredProtocol(existing.getProtocol()), preset) : preset.defaultProtocol();

        // Raw header patch (V9_1 semantics), then fields → built headers (which win).
        applyHeaderPatch(headers, input.headers());
        Map<String, String> derived = ObservabilityPresetFields.readFromHeaders(preset, headers);
        boolean rebuild = fresh || input.fields() != null;
        Map<String, String> given = input.fields() == null ? Map.of() : input.fields();
        Map<String, String> settings = new LinkedHashMap<>();
        Map<String, String> values = new LinkedHashMap<>();
        for (Field f : spec.fields()) {
            String key = f.key();
            String value;
            if (f.secret()) {
                String v = given.get(key);
                value = v != null && !v.isBlank() ? v.trim() : derived.get(key);
            } else {
                boolean hasKey = given.containsKey(key);
                if (hasKey) {
                    value = given.get(key) == null ? null : given.get(key).trim();
                } else {
                    value = baseSettings.containsKey(key) ? baseSettings.get(key) : derived.get(key);
                }
                if ((value == null || value.isEmpty()) && f.defaultValue() != null && (hasKey || !baseSettings.containsKey(key))) {
                    value = f.defaultValue();
                }
                if (hasKey && value != null && !value.isEmpty() && f.options() != null
                        && !f.options().stream().map(ObservabilityPresetFields.Option::value).toList().contains(value)) {
                    throw new InvalidFieldException("fields." + key, "Choose one of: " + f.options().stream()
                            .map(ObservabilityPresetFields.Option::value).collect(Collectors.joining(", ")) + ".");
                }
                if (value != null && !value.isEmpty()) {
                    settings.put(key, value);
                }
            }
            if (value != null && !value.isEmpty()) {
                checkFieldValue(key, f.label(), value);
                values.put(key, value);
            } else if (rebuild && f.required()) {
                throw new InvalidFieldException("fields." + key, "Enter the " + f.label().toLowerCase(Locale.ROOT) + ".");
            }
        }
        if (region != null) {
            settings.put(ObservabilityPresetFields.REGION_KEY, region);
        }
        if (rebuild) {
            for (String managed : spec.managedHeaders()) {
                removeIgnoreCase(headers, managed);
            }
            ObservabilityPresetFields.buildHeaders(preset, values).forEach((k, v) -> {
                removeIgnoreCase(headers, k);
                headers.put(k, v);
            });
        }
        if (headers.size() > MAX_HEADERS) {
            throw new InvalidFieldException("headers", "At most " + MAX_HEADERS + " headers per destination.");
        }

        Map<String, String> resource = ObservabilityPresetFields.resourceAttributes(preset, settings, projectName(project));

        List<UUID> environmentIds = input.environmentIds() != null
                ? requireEnvironments(projectId, input.environmentIds())
                : existing != null ? parseEnvironmentIds(existing.getEnvironmentIds()) : List.of();
        return new Effective(preset, endpoint, protocol, region, settings, headers, resource, environmentIds);
    }

    /** SHA-256 over {destinationId, preset, endpoint, protocol, headers (plaintext), resourceAttributes} (§6). */
    String connectionHash(UUID destinationId, Effective e) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("destinationId", destinationId == null ? null : destinationId.toString());
        payload.put("preset", e.preset().id());
        payload.put("endpoint", e.endpoint());
        payload.put("protocol", e.protocol().wireName());
        payload.put("headers", e.headers());
        payload.put("resourceAttributes", e.resourceAttributes());
        return testRuns.hash(payload, List.of());
    }

    private void apply(ObservabilityDestinationEntity entity, Effective e, Map<String, String> storedPlain) {
        entity.setPreset(e.preset().id());
        entity.setEndpoint(e.endpoint());
        entity.setProtocol(e.protocol().wireName());
        entity.setSettings(new LinkedHashMap<>(e.settings()));
        entity.setEnvironmentIds(e.environmentIds().stream().map(UUID::toString).collect(Collectors.toCollection(ArrayList::new)));
        Map<String, String> storedEncrypted = entity.getHeaders() == null ? Map.of() : entity.getHeaders();
        Map<String, String> encrypted = new LinkedHashMap<>();
        e.headers().forEach((name, value) -> {
            // Keep the stored ciphertext for an unchanged header (no needless re-encryption).
            boolean unchanged = value.equals(storedPlain.get(name)) && storedEncrypted.containsKey(name);
            encrypted.put(name, unchanged ? storedEncrypted.get(name) : cipher.encryptToBase64(value));
        });
        entity.setHeaders(encrypted);
    }

    private static void markPassed(ObservabilityDestinationEntity entity, Instant at) {
        entity.setLastTestStatus(TEST_PASSED);
        entity.setLastTestAt(at);
        entity.setLastTestHttpStatus(null);
        entity.setLastTestMessage("Test passed before saving.");
    }

    private Map<String, String> decryptAll(Map<String, String> encrypted) {
        Map<String, String> plain = new LinkedHashMap<>();
        if (encrypted == null) {
            return plain;
        }
        for (Map.Entry<String, String> e : encrypted.entrySet()) {
            try {
                plain.put(e.getKey(), cipher.decryptFromBase64(e.getValue()));
            } catch (RuntimeException ex) {
                throw new InvalidFieldException("headers", "The stored value of " + e.getKey()
                        + " can't be decrypted (was the encryption key changed?). Re-enter it.");
            }
        }
        return plain;
    }

    private List<UUID> requireEnvironments(UUID projectId, List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Set<UUID> known = environmentRepository.findByProjectId(projectId).stream().map(EnvironmentEntity::getId)
                .collect(Collectors.toSet());
        LinkedHashSet<UUID> result = new LinkedHashSet<>();
        for (UUID id : ids) {
            if (id == null || !known.contains(id)) {
                throw new InvalidFieldException("environmentIds", "Environment " + id + " isn't part of this project.");
            }
            result.add(id);
        }
        return List.copyOf(result);
    }

    static List<UUID> parseEnvironmentIds(List<String> stored) {
        if (stored == null) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        for (String s : stored) {
            try {
                result.add(UUID.fromString(s));
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // Skip a malformed entry.
            }
        }
        return List.copyOf(result);
    }

    static String projectName(ProjectEntity project) {
        if (project == null) {
            return null;
        }
        return project.getName() != null && !project.getName().isBlank() ? project.getName() : project.getSlug();
    }

    // --- validation ------------------------------------------------------------------------------

    static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new InvalidFieldException("name", "Enter a name.");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new InvalidFieldException("name", "The name is too long (max " + MAX_NAME_LENGTH + " characters).");
        }
        return trimmed;
    }

    static ObservabilityPreset requirePreset(String preset) {
        if (preset == null || preset.isBlank()) {
            throw new InvalidFieldException("preset", "Choose a preset.");
        }
        return ObservabilityPreset.find(preset).orElseThrow(() -> new InvalidFieldException("preset",
                "Unknown preset \"" + preset.trim() + "\"."));
    }

    /** Protocols a preset accepts: Langfuse and Datadog only ingest OTLP/HTTP. */
    static List<OtlpProtocol> supportedProtocols(ObservabilityPreset preset) {
        return switch (preset) {
            case LANGFUSE, DATADOG -> List.of(OtlpProtocol.HTTP_PROTOBUF);
            default -> List.of(OtlpProtocol.HTTP_PROTOBUF, OtlpProtocol.GRPC);
        };
    }

    static OtlpProtocol resolveProtocol(String protocol, ObservabilityPreset preset) {
        OtlpProtocol parsed;
        try {
            parsed = OtlpProtocol.parse(protocol);
        } catch (IllegalArgumentException e) {
            throw new InvalidFieldException("protocol", "Use http/protobuf or grpc.");
        }
        return requireSupported(parsed == null ? preset.defaultProtocol() : parsed, preset);
    }

    private static OtlpProtocol requireSupported(OtlpProtocol protocol, ObservabilityPreset preset) {
        if (!supportedProtocols(preset).contains(protocol)) {
            throw new InvalidFieldException("protocol", preset.label() + " only accepts http/protobuf.");
        }
        return protocol;
    }

    private static OtlpProtocol parseStoredProtocol(String stored) {
        try {
            OtlpProtocol parsed = OtlpProtocol.parse(stored);
            return parsed == null ? OtlpProtocol.HTTP_PROTOBUF : parsed;
        } catch (IllegalArgumentException e) {
            return OtlpProtocol.HTTP_PROTOBUF;
        }
    }

    /** RFC 9110 token characters. */
    static boolean isValidHeaderName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_HEADER_NAME_LENGTH) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void checkFieldValue(String key, String label, String value) {
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_HEADER_VALUE_BYTES) {
            throw new InvalidFieldException("fields." + key, label + " is too long (max 4 KB).");
        }
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\0') >= 0) {
            throw new InvalidFieldException("fields." + key, label + " can't contain line breaks.");
        }
    }

    /**
     * Applies a raw header patch to a plaintext map: non-empty value → set/replace (header names match
     * case-insensitively, the request's spelling wins), {@code ""}/{@code null} → remove, names not
     * mentioned → kept.
     */
    static void applyHeaderPatch(Map<String, String> headers, Map<String, String> patch) {
        if (patch == null) {
            return;
        }
        for (Map.Entry<String, String> e : patch.entrySet()) {
            String name = e.getKey() == null ? "" : e.getKey().trim();
            if (!isValidHeaderName(name)) {
                throw new InvalidFieldException("headers", "\"" + (e.getKey() == null ? "" : e.getKey())
                        + "\" isn't a valid header name (letters, digits and !#$%&'*+-.^_`|~ only, max "
                        + MAX_HEADER_NAME_LENGTH + ").");
            }
            String value = e.getValue();
            if (value != null && !value.isEmpty()) {
                if (value.getBytes(StandardCharsets.UTF_8).length > MAX_HEADER_VALUE_BYTES) {
                    throw new InvalidFieldException("headers." + name, "The value of " + name + " is too long (max 4 KB).");
                }
                if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\0') >= 0) {
                    throw new InvalidFieldException("headers." + name, "The value of " + name + " can't contain line breaks.");
                }
            }
            removeIgnoreCase(headers, name);
            if (value != null && !value.isBlank()) {
                headers.put(name, value.trim());
            }
        }
        if (headers.size() > MAX_HEADERS) {
            throw new InvalidFieldException("headers", "At most " + MAX_HEADERS + " headers per destination.");
        }
    }

    private static void removeIgnoreCase(Map<String, String> headers, String name) {
        new ArrayList<>(headers.keySet()).stream().filter(k -> k.equalsIgnoreCase(name)).forEach(headers::remove);
    }

    // --- mapping ---------------------------------------------------------------------------------

    static ObservabilityDestinationSummary toSummary(ObservabilityDestinationEntity entity) {
        Map<String, String> storedHeaders = entity.getHeaders() == null ? Map.of() : entity.getHeaders();
        List<ObservabilityDestinationSummary.HeaderState> headers = storedHeaders.keySet().stream()
                .map(name -> new ObservabilityDestinationSummary.HeaderState(name, true)).toList();
        ObservabilityPreset preset = ObservabilityPreset.find(entity.getPreset()).orElse(null);
        Map<String, String> settings = entity.getSettings() == null ? Map.of() : entity.getSettings();
        Map<String, String> fields = new LinkedHashMap<>();
        List<String> secretsSet = new ArrayList<>();
        String region = null;
        if (preset != null) {
            Spec spec = ObservabilityPresetFields.spec(preset);
            for (Field f : spec.fields()) {
                if (f.secret()) {
                    if (f.header() != null && storedHeaders.keySet().stream().anyMatch(k -> k.equalsIgnoreCase(f.header()))) {
                        secretsSet.add(f.key());
                    }
                } else if (settings.get(f.key()) != null) {
                    fields.put(f.key(), settings.get(f.key()));
                }
            }
            String r = settings.get(ObservabilityPresetFields.REGION_KEY);
            region = r != null && spec.region(r).isPresent() ? r : null;
        }
        ObservabilityDestinationSummary.LastTest lastTest = entity.getLastTestStatus() == null ? null
                : new ObservabilityDestinationSummary.LastTest(entity.getLastTestStatus(), entity.getLastTestAt(),
                entity.getLastTestHttpStatus(), entity.getLastTestMessage());
        return new ObservabilityDestinationSummary(entity.getId(), entity.getProjectId(), entity.getName(), entity.getPreset(),
                entity.getEndpoint(), entity.getProtocol(), headers, entity.isEnabled(), entity.isCaptureContent(),
                entity.getCreatedAt(), entity.getUpdatedAt(), region, fields, secretsSet,
                parseEnvironmentIds(entity.getEnvironmentIds()), lastTest);
    }

    static ObservabilityPresetView toView(ObservabilityPreset preset) {
        Spec spec = ObservabilityPresetFields.spec(preset);
        return new ObservabilityPresetView(preset.id(), preset.label(), spec.tagline(), preset.defaultEndpoint(),
                preset.defaultProtocol().wireName(),
                supportedProtocols(preset).stream().map(OtlpProtocol::wireName).toList(),
                preset.headers().stream().map(h -> new ObservabilityPresetView.HeaderHint(h.name(), h.placeholder(), h.required())).toList(),
                preset.docsUrl(),
                spec.regions().stream().map(r -> new ObservabilityPresetView.RegionView(r.id(), r.label(), r.endpoint())).toList(),
                spec.fields().stream().map(f -> new ObservabilityPresetView.FieldView(f.key(), f.label(), f.kind(), f.required(),
                        f.placeholder(), f.help(),
                        f.options() == null ? null : f.options().stream()
                                .map(o -> new ObservabilityPresetView.OptionView(o.value(), o.label())).toList(),
                        f.defaultValue())).toList(),
                spec.freeHeaders());
    }
}
