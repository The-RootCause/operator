package com.platform.application.connections;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * "Nothing is saved until the test passes" (contract v2 §0). Every draft-test endpoint records its
 * outcome here and returns the {@code testRunId}; a save must present a {@code testRunId} that
 * (a) exists and is ≤ 15 minutes old, (b) belongs to the same project + connection type, (c) was run
 * on a payload with the same {@link #hash} and (d) passed — or failed only in environments the save
 * explicitly lists in {@code skippedEnvironments}. Otherwise {@link TestRequiredException} (409).
 *
 * <p>In-memory (single backend instance, 15-minute lifetime — a restart simply means "test again").
 * The payload hash is SHA-256 over canonical JSON (keys sorted) of the payload minus fields that
 * don't affect what was tested (the caller passes them: e.g. {@code testRunId}, {@code name},
 * post-test steps like {@code attachKnowledgeBaseIds}). A pasted {@code secretValue} IS part of the
 * hash (only its hash is kept in memory, never the value).
 */
@Component
public class TestRunRegistry {

    public static final Duration TTL = Duration.ofMinutes(15);

    private record Run(UUID projectId, ConnectionType type, String payloadHash, boolean passed,
                       Set<UUID> failedEnvironments, Instant at) {
    }

    private final Map<String, Run> runs = new ConcurrentHashMap<>();
    private final ObjectMapper canonical = JsonMapper.builder()
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .findAndAddModules()
            .build();
    private final Clock clock;

    public TestRunRegistry() {
        this(Clock.systemUTC());
    }

    TestRunRegistry(Clock clock) {
        this.clock = clock;
    }

    /** SHA-256 of the canonical JSON of {@code payload} without the {@code excludedTopLevelKeys}. */
    public String hash(Object payload, Collection<String> excludedTopLevelKeys) {
        JsonNode tree = canonical.valueToTree(payload);
        if (tree instanceof ObjectNode object && excludedTopLevelKeys != null) {
            object.remove(excludedTopLevelKeys);
        }
        try {
            // Re-read through a TreeMap-ordering serializer: ObjectNode keeps insertion order, so sort explicitly.
            Object sorted = canonical.treeToValue(tree, Object.class);
            byte[] bytes = canonical.writeValueAsString(sorted).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("Could not hash test payload", e);
        }
    }

    /** Records a draft-test outcome; returns the new {@code testRunId}. */
    public String record(UUID projectId, ConnectionType type, String payloadHash, boolean passed, Set<UUID> failedEnvironments) {
        evictExpired();
        String id = UUID.randomUUID().toString();
        runs.put(id, new Run(projectId, type, payloadHash, passed, failedEnvironments == null ? Set.of() : Set.copyOf(failedEnvironments),
                clock.instant()));
        return id;
    }

    /**
     * Simple form: registers a <b>passing</b> run of connection type {@code type} (a
     * {@link ConnectionType} name) for {@code payloadHash}. Pair with {@link #require}.
     */
    public String register(String type, String payloadHash) {
        return record(null, ConnectionType.valueOf(type), payloadHash, true, Set.of());
    }

    /** Simple form: 409 {@code test_required} unless {@code testRunId} is a passing, unexpired run for {@code payloadHash}. */
    public void require(String testRunId, String payloadHash) {
        if (testRunId == null || testRunId.isBlank()) {
            throw new TestRequiredException("Run the connection test before saving");
        }
        Run run = runs.get(testRunId);
        if (run == null || run.at().plus(TTL).isBefore(clock.instant())) {
            throw new TestRequiredException("The test run expired or is unknown — run the test again before saving");
        }
        if (!run.payloadHash().equals(payloadHash)) {
            throw new TestRequiredException("The settings changed since the last test — run the test again before saving");
        }
        if (!run.passed()) {
            throw new TestRequiredException("The last test didn't pass — fix the failing checks first");
        }
    }

    public void requirePassing(UUID projectId, ConnectionType type, String testRunId, String payloadHash) {
        requirePassing(projectId, type, testRunId, payloadHash, Set.of());
    }

    public void requirePassing(UUID projectId, ConnectionType type, String testRunId, String payloadHash,
                               Collection<UUID> skippedEnvironments) {
        if (testRunId == null || testRunId.isBlank()) {
            throw new TestRequiredException("Run the connection test before saving");
        }
        Run run = runs.get(testRunId);
        if (run == null || run.at().plus(TTL).isBefore(clock.instant())) {
            throw new TestRequiredException("The test run expired or is unknown — run the test again before saving");
        }
        if (!Objects.equals(run.projectId(), projectId) || run.type() != type) {
            throw new TestRequiredException("That test run belongs to a different connection — run the test again");
        }
        if (!run.payloadHash().equals(payloadHash)) {
            throw new TestRequiredException("The settings changed since the last test — run the test again before saving");
        }
        if (!run.passed()) {
            Set<UUID> skipped = skippedEnvironments == null ? Set.of() : Set.copyOf(skippedEnvironments);
            boolean onlySkippedFailed = !run.failedEnvironments().isEmpty() && skipped.containsAll(run.failedEnvironments());
            if (!onlySkippedFailed) {
                throw new TestRequiredException("The last test didn't pass — fix the failing checks (or skip those environments) first");
            }
        }
    }

    private void evictExpired() {
        Instant cutoff = clock.instant().minus(TTL);
        runs.values().removeIf(run -> run.at().isBefore(cutoff));
    }
}
