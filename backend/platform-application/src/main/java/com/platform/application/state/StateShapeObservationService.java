package com.platform.application.state;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.config.StateProperties;
import com.platform.application.environment.StateVariableService;
import com.platform.application.environment.StateVariableSummary;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Schema detection for repeated initialization shapes: observes every caller-supplied state payload
 * (start endpoints, Voiceflow interact {@code state.variables}, the runtime transcript state API,
 * {@code PATCH /api/v1/conversations/{id}/state}) into {@code state_shape_observations}
 * ({@code V7_1__state_shape_observations.sql}) and turns repeated undeclared keys into suggested
 * {@code state_variable_declarations}.
 *
 * <p><b>Off the request path</b>: {@link #observe} only copies the (already validated, ≤ 100 keys /
 * 64 KB) entries into a task on a single background thread with a bounded queue
 * ({@value #QUEUE_CAPACITY}); when the queue is full the observation is dropped (it's a heuristic
 * index, never a source of truth). Each task is one transaction: placeholder rows
 * ({@code INSERT ... ON CONFLICT DO NOTHING}), one {@code SELECT ... FOR UPDATE} over the payload's
 * keys (safe across several backend instances), the merge in Java ({@link StateShapeInference}),
 * a batched {@code UPDATE}, and the environment's payload counter. A failure is logged, never
 * propagated. {@code platform.state.schema-detection.async=false} runs it inline (tests).
 *
 * <p><b>Suggestions</b> ({@link #suggestions}, rules in {@link #buildSuggestions}): an undeclared,
 * non-dismissed key seen ≥ {@code platform.state.schema-detection.min-occurrences} (default 3) times;
 * plus every declared key whose observed non-null types don't fit its declared type (a
 * "type mismatch" warning — observations come from validated payloads, so in practice that's
 * history from before the key was declared or before its type was changed).
 */
@Service
public class StateShapeObservationService {

    private static final Logger log = LoggerFactory.getLogger(StateShapeObservationService.class);
    static final int QUEUE_CAPACITY = 1000;
    private static final TypeReference<Map<String, Long>> TYPE_COUNTS = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final TypeReference<List<JsonNode>> NODES = new TypeReference<>() {
    };

    /** Where an observed payload came from (stored as the lower-case wire name). */
    public enum Source {
        START, VOICEFLOW, TRANSCRIPT, PATCH, V4;

        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** One {@code state_shape_observations} row, as read for listing. */
    public record ObservationRow(
            String key, String inferredType, JsonNode shape, long occurrences, List<String> sources,
            List<JsonNode> examples, boolean redacted, Instant firstSeen, Instant lastSeen, boolean dismissed) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;
    private final StateVariableService stateVariableService;
    private final AgentRepository agentRepository;
    private final ConversationRepository conversationRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;
    private final boolean enabled;
    private final boolean async;
    private final int minOccurrences;
    private final ThreadPoolExecutor executor;

    public StateShapeObservationService(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            StateVariableService stateVariableService,
            AgentRepository agentRepository,
            ConversationRepository conversationRepository,
            EnvironmentRepository environmentRepository,
            ProjectRepository projectRepository,
            AuditService auditService,
            StateProperties properties) {
        StateProperties.SchemaDetection config = properties.schemaDetection();
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
        this.stateVariableService = stateVariableService;
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
        this.enabled = config.enabled();
        this.async = config.async();
        this.minOccurrences = Math.max(1, config.minOccurrences());
        this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), runnable -> {
                    Thread thread = new Thread(runnable, "state-shape-observer");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    public int minOccurrences() {
        return minOccurrences;
    }

    /** Observes a validated payload for {@code environmentId}. Never throws. */
    public void observe(UUID environmentId, Map<String, JsonNode> entries, Source source) {
        if (environmentId == null) {
            return;
        }
        submit(() -> environmentId, entries, source);
    }

    /** {@link #observe} against the environment {@code agentId} lives in (resolved off-thread). */
    public void observeForAgent(UUID agentId, Map<String, JsonNode> entries, Source source) {
        submit(() -> agentRepository.findById(agentId).map(AgentEntity::getEnvironmentId).orElse(null), entries, source);
    }

    /** {@link #observe} against the environment {@code conversationId} lives in (resolved off-thread). */
    public void observeForConversation(UUID conversationId, Map<String, JsonNode> entries, Source source) {
        submit(() -> conversationRepository.findById(conversationId).map(ConversationEntity::getEnvironmentId).orElse(null),
                entries, source);
    }

    private void submit(Supplier<UUID> environment, Map<String, JsonNode> entries, Source source) {
        if (!enabled || entries == null || entries.isEmpty()) {
            return;
        }
        Map<String, JsonNode> copy = new LinkedHashMap<>(entries);
        Instant observedAt = Instant.now();
        Runnable task = () -> {
            try {
                UUID environmentId = environment.get();
                if (environmentId != null) {
                    record(environmentId, copy, source, observedAt);
                }
            } catch (RuntimeException e) {
                log.warn("State shape observation failed ({} keys, source {}); ignored.", copy.size(), source.wire(), e);
            }
        };
        if (!async) {
            task.run();
            return;
        }
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            log.debug("State shape observation queue full; dropping one observation.");
        }
    }

    /** Synchronously merges one payload into the store (one transaction). */
    void record(UUID environmentId, Map<String, JsonNode> entries, Source source, Instant observedAt) {
        List<String> keys = entries.keySet().stream().limit(100).toList();
        if (keys.isEmpty()) {
            return;
        }
        transactions.executeWithoutResult(status -> {
            jdbc.batchUpdate("INSERT INTO state_shape_observations (environment_id, key) VALUES (?, ?) "
                    + "ON CONFLICT (environment_id, key) DO NOTHING",
                    keys.stream().map(key -> new Object[] {environmentId, key}).toList());
            String placeholders = String.join(",", Collections.nCopies(keys.size(), "?"));
            List<Object> args = new ArrayList<>();
            args.add(environmentId);
            args.addAll(keys);
            Map<String, Object[]> current = new HashMap<>();
            jdbc.query("SELECT key, type_counts::text, shape::text, occurrences, sources::text, examples::text, "
                            + "first_seen_at FROM state_shape_observations WHERE environment_id = ? AND key IN ("
                            + placeholders + ") FOR UPDATE",
                    rs -> {
                        current.put(rs.getString(1), new Object[] {rs.getString(2), rs.getString(3), rs.getLong(4),
                                rs.getString(5), rs.getString(6), rs.getTimestamp(7)});
                    }, args.toArray());

            List<Object[]> updates = new ArrayList<>();
            for (String key : keys) {
                Object[] row = current.get(key);
                if (row == null) {
                    continue;
                }
                JsonNode value = entries.get(key);
                Map<String, Long> typeCounts = new TreeMap<>(read((String) row[0], TYPE_COUNTS, Map.of()));
                typeCounts.merge(StateShapeInference.typeOf(value), 1L, Long::sum);
                ObjectNode shape = StateShapeInference.mergeShape(
                        row[1] == null ? null : (ObjectNode) read((String) row[1], new TypeReference<JsonNode>() {
                        }, null),
                        StateShapeInference.shapeOf(value));
                long occurrences = (Long) row[2] + 1;
                Set<String> sources = new LinkedHashSet<>(read((String) row[3], STRINGS, List.of()));
                sources.add(source.wire());
                boolean redacted = StateShapeInference.looksSecret(key);
                List<JsonNode> examples = new ArrayList<>(redacted ? List.of() : read((String) row[4], NODES, List.of()));
                JsonNode example = StateShapeInference.exampleOf(key, value);
                if (example != null && examples.size() < StateShapeInference.MAX_EXAMPLES && !examples.contains(example)) {
                    examples.add(example);
                }
                Timestamp firstSeen = (Long) row[2] == 0 ? Timestamp.from(observedAt) : (Timestamp) row[5];
                updates.add(new Object[] {
                        StateShapeInference.unionOfCounts(typeCounts), write(typeCounts), write(shape), occurrences,
                        write(sources), write(examples), redacted, firstSeen, Timestamp.from(observedAt),
                        environmentId, key});
            }
            jdbc.batchUpdate("UPDATE state_shape_observations SET inferred_type = ?, type_counts = ?::jsonb, "
                    + "shape = ?::jsonb, occurrences = ?, sources = ?::jsonb, examples = ?::jsonb, redacted = ?, "
                    + "first_seen_at = ?, last_seen_at = ? WHERE environment_id = ? AND key = ?", updates);
            jdbc.update("INSERT INTO state_shape_environment_stats (environment_id, observations, updated_at) "
                    + "VALUES (?, 1, ?) ON CONFLICT (environment_id) DO UPDATE SET "
                    + "observations = state_shape_environment_stats.observations + 1, updated_at = excluded.updated_at",
                    environmentId, Timestamp.from(observedAt));
        });
    }

    /** The environment's suggestions and type-mismatch warnings (see class javadoc). */
    public List<StateShapeSuggestion> suggestions(UUID environmentId) {
        List<ObservationRow> rows = jdbc.query("SELECT key, inferred_type, shape::text, occurrences, sources::text, "
                + "examples::text, redacted, first_seen_at, last_seen_at, dismissed_at FROM state_shape_observations "
                + "WHERE environment_id = ? AND occurrences > 0", this::mapRow, environmentId);
        Long total = jdbc.query("SELECT observations FROM state_shape_environment_stats WHERE environment_id = ?",
                rs -> rs.next() ? rs.getLong(1) : 0L, environmentId);
        Map<String, String> declaredTypes = stateVariableService.listByEnvironment(environmentId).stream()
                .collect(Collectors.toMap(StateVariableSummary::key, StateVariableSummary::type, (a, b) -> a));
        return buildSuggestions(rows, declaredTypes, total == null ? 0 : total, minOccurrences);
    }

    /**
     * Pure listing rules: undeclared + not dismissed + occurrences ≥ {@code minOccurrences} → a
     * suggestion; declared + observed types don't fit the declaration → a mismatch warning (shown
     * regardless of threshold or dismissal); everything else is omitted. Mismatches first, then by
     * occurrences (desc), then key.
     */
    static List<StateShapeSuggestion> buildSuggestions(
            List<ObservationRow> rows, Map<String, String> declaredTypes, long totalObservations, int minOccurrences) {
        List<StateShapeSuggestion> result = new ArrayList<>();
        for (ObservationRow row : rows) {
            String declaredType = declaredTypes.get(row.key());
            boolean declared = declaredType != null;
            boolean mismatch = declared && !StateShapeInference.matchesDeclared(declaredType, row.inferredType());
            if (declared ? !mismatch : (row.dismissed() || row.occurrences() < minOccurrences)) {
                continue;
            }
            double ratio = totalObservations <= 0 ? 0 : Math.min(1.0, (double) row.occurrences() / totalObservations);
            result.add(new StateShapeSuggestion(
                    row.key(), row.inferredType(), StateShapeInference.declarationType(row.inferredType()),
                    StateShapeInference.isStructured(row.inferredType()) ? row.shape() : null,
                    row.occurrences(), Math.round(ratio * 1000) / 1000.0, row.firstSeen(), row.lastSeen(),
                    row.sources(), row.redacted() ? List.of() : row.examples(), row.redacted(),
                    StateShapeInference.isInconsistent(row.inferredType()), declared, declaredType, mismatch));
        }
        result.sort(Comparator.comparing((StateShapeSuggestion s) -> !s.declaredTypeMismatch())
                .thenComparing(StateShapeSuggestion::occurrences, Comparator.reverseOrder())
                .thenComparing(StateShapeSuggestion::key));
        return result;
    }

    /**
     * Promotes an observed key to a declaration via {@link StateVariableService#create}:
     * {@code type} defaults to the inferred declaration type (400 {@code field: "type"} if
     * ambiguous); {@code description} defaults to "Detected from N initializations."; the default
     * value is whatever the caller passes, else none — deliberately no typed zero value ({@code ""},
     * {@code 0}, ...), which would be seeded into every new conversation and silently defeat
     * templates' {@code | default:} filters.
     */
    public StateVariableSummary declare(UUID environmentId, String key, String type, String description,
                                        JsonNode defaultValue, String actorPrincipal) {
        ObservationRow row = find(environmentId, key)
                .orElseThrow(() -> new NoSuchElementException("No observed state key '" + key + "' in this environment"));
        String resolvedType = type != null && !type.isBlank()
                ? type.trim().toUpperCase(Locale.ROOT)
                : StateShapeInference.declarationType(row.inferredType());
        if (resolvedType == null) {
            throw new InvalidFieldException("type", "State key '" + key + "' was observed as " + row.inferredType()
                    + "; pass type explicitly (STRING/NUMBER/BOOLEAN/OBJECT/ARRAY).");
        }
        String resolvedDescription = description != null && !description.isBlank() ? description
                : "Detected from " + row.occurrences() + " initializations.";
        return stateVariableService.create(environmentId, key, resolvedType, resolvedDescription,
                defaultValue == null || defaultValue.isNull() ? null : defaultValue, actorPrincipal);
    }

    /** Hides an undeclared key from suggestions (observation keeps counting). 404 if never observed. */
    public void dismiss(UUID environmentId, String key, String actorPrincipal) {
        int updated = jdbc.update("UPDATE state_shape_observations SET dismissed_at = now(), dismissed_by = ? "
                + "WHERE environment_id = ? AND key = ? AND occurrences > 0", actorPrincipal, environmentId, key);
        if (updated == 0) {
            throw new NoSuchElementException("No observed state key '" + key + "' in this environment");
        }
        UUID[] scope = environmentRepository.findById(environmentId)
                .map(EnvironmentEntity::getProjectId)
                .flatMap(projectRepository::findById)
                .map(project -> new UUID[] {project.getOrganizationId(), project.getId()})
                .orElse(null);
        if (scope != null) {
            auditService.record(ActorType.USER, actorPrincipal, "state.suggestion.dismiss", "StateShapeObservation",
                    null, null, objectMapper.createObjectNode().put("key", key), null, null,
                    scope[0], scope[1], environmentId);
        }
    }

    private Optional<ObservationRow> find(UUID environmentId, String key) {
        return jdbc.query("SELECT key, inferred_type, shape::text, occurrences, sources::text, examples::text, "
                        + "redacted, first_seen_at, last_seen_at, dismissed_at FROM state_shape_observations "
                        + "WHERE environment_id = ? AND key = ? AND occurrences > 0", this::mapRow, environmentId, key)
                .stream().findFirst();
    }

    private ObservationRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new ObservationRow(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3) == null ? null : read(rs.getString(3), new TypeReference<JsonNode>() {
                }, null),
                rs.getLong(4),
                read(rs.getString(5), STRINGS, List.of()),
                read(rs.getString(6), NODES, List.of()),
                rs.getBoolean(7),
                rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) != null);
    }

    private <T> T read(String json, TypeReference<T> type, T fallback) {
        if (json == null) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            return fallback;
        }
    }

    private String write(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
