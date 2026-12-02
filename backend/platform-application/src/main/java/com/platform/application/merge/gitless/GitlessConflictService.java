package com.platform.application.merge.gitless;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.entity.SyncConflictKind;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Persisted, resolvable gitless merge conflicts. A gitless merge that meets a CONFLICT used
 * to refuse with nothing stored, so {@code GET /environments/{envId}/conflicts} stayed empty and
 * "Keep yours / Keep target" had nothing to act on; the only way out was hand-editing both sides
 * until identical.
 *
 * <p><b>Rows</b>: one {@code sync_conflicts} row per conflicting entity per (source, target) pair —
 * {@code kind = GITLESS_MERGE_CONFLICT}, {@code environment_id} = merge source (the environment
 * whose merge page lists it), {@code target_environment_id} = merge target, {@code entity_id} = the
 * target-side entity id. {@code base_sha}/{@code ours_sha}/{@code theirs_sha} are canonical content
 * hashes of base / source / target: the conflict's <b>fingerprint</b>. {@code details} holds the
 * per-field base/source/target values ({@link #detailsFor}) and, once resolved, the resolution.
 *
 * <p><b>Lifecycle</b>: every preview and merge {@link #record}s the current conflicts — a new
 * conflict opens a row ({@code OPEN}); an unchanged one keeps its row (and its resolution); an
 * {@code OPEN} row whose sides changed is refreshed in place; a {@code RESOLVED} row whose sides
 * changed is {@code SUPERSEDED} by a new {@code OPEN} one (a resolution only ever applies to the
 * exact contents it was chosen against); a row whose entity no longer conflicts becomes
 * {@code OBSOLETE}. {@link #resolve} stores a resolution ({@code RESOLVED}); the next merge
 * {@link #applyResolutions applies} it inside the merge transaction, and the row becomes
 * {@code MERGED}.
 *
 * <p><b>Resolutions</b>: {@code keep-source} / {@code keep-target} for the whole entity, or
 * {@code fields} with a choice per conflicting path — {@code SOURCE}, {@code TARGET}, or
 * {@code CUSTOM} with an edited value. Only the conflicting fields are decided by the resolution;
 * every other field still merges normally. Delete-vs-modify conflicts (path {@code *}) are
 * source-or-target only; the target's main agent can never be deleted by a resolution.
 */
@Service
public class GitlessConflictService {

    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_RESOLVED = "RESOLVED";
    public static final String STATUS_MERGED = "MERGED";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";
    public static final String STATUS_OBSOLETE = "OBSOLETE";

    public static final String KEEP_SOURCE = "keep-source";
    public static final String KEEP_TARGET = "keep-target";
    public static final String FIELDS = "fields";

    public static final String CHOICE_SOURCE = "SOURCE";
    public static final String CHOICE_TARGET = "TARGET";
    public static final String CHOICE_CUSTOM = "CUSTOM";

    /** Identity fields: changing them to a hand-typed value could collide or break the row. */
    private static final Set<String> NO_CUSTOM_FIELDS = Set.of(GitlessFieldMerge.WHOLE_ENTITY, "kind");
    /** Canonical documents reference models and connections by slug, so no field takes a raw id. */
    private static final Set<String> UUID_FIELDS = Set.of();

    public enum ConflictKind { FIELDS, ADD_ADD, SOURCE_DELETED, TARGET_DELETED }

    /** One per-path choice of a {@code fields} resolution. {@code value} is only read for {@code CUSTOM}. */
    public record FieldChoice(String path, String choice, JsonNode value) {
    }

    /** The diff with every resolved conflict turned into its resolved action, plus the rows used. */
    public record Plan(GitlessDiffResult diff, List<SyncConflictEntity> appliedResolutions) {
    }

    private final SyncConflictRepository syncConflictRepository;
    private final ObjectMapper objectMapper;

    public GitlessConflictService(SyncConflictRepository syncConflictRepository, ObjectMapper objectMapper) {
        this.syncConflictRepository = syncConflictRepository;
        this.objectMapper = objectMapper;
    }

    public static ConflictKind conflictKind(GitlessEntityDiff entry) {
        if (entry.sourceContent() == null) {
            return ConflictKind.SOURCE_DELETED;
        }
        if (entry.targetContent() == null) {
            return ConflictKind.TARGET_DELETED;
        }
        return entry.baseContent() == null ? ConflictKind.ADD_ADD : ConflictKind.FIELDS;
    }

    /** The registry key ({@code agent} / {@code tool} / {@code knowledgeBase} / …) — the {@code sync_conflicts.entity_type} convention. */
    public static String entityTypeColumn(String snapshotType) {
        return DefinitionKinds.forSnapshotType(snapshotType)
                .map(DefinitionKind::key)
                .orElseThrow(() -> new IllegalArgumentException("Unknown definition type " + snapshotType));
    }

    /**
     * Brings the persisted conflict rows for {@code (sourceEnvironmentId, targetEnvironmentId)} in
     * line with {@code conflicts} (the diff's CONFLICT entries, before any resolution is applied) —
     * see the class javadoc for the lifecycle.
     */
    public void record(UUID sourceEnvironmentId, UUID targetEnvironmentId, List<GitlessEntityDiff> conflicts, UUID targetMainAgentId) {
        List<SyncConflictEntity> live = liveRows(sourceEnvironmentId, targetEnvironmentId);
        List<SyncConflictEntity> matched = new ArrayList<>();
        List<SyncConflictEntity> handled = new ArrayList<>();
        Instant now = Instant.now();
        for (GitlessEntityDiff entry : conflicts) {
            if (entry.action() != GitlessDiffAction.CONFLICT) {
                continue;
            }
            Optional<SyncConflictEntity> existing = live.stream()
                    .filter(row -> sameEntity(row, entry))
                    .findFirst();
            ObjectNode details = detailsFor(entry, sourceEnvironmentId, targetEnvironmentId, targetMainAgentId);
            if (existing.isPresent() && sameFingerprint(existing.get(), entry)) {
                matched.add(existing.get());
                continue;
            }
            if (existing.isPresent() && STATUS_OPEN.equals(existing.get().getStatus())) {
                SyncConflictEntity row = existing.get();
                setFingerprint(row, entry);
                row.setDetails(details);
                syncConflictRepository.save(row);
                matched.add(row);
                continue;
            }
            if (existing.isPresent()) {
                SyncConflictEntity superseded = existing.get();
                superseded.setStatus(STATUS_SUPERSEDED);
                superseded.setResolvedAt(superseded.getResolvedAt() == null ? now : superseded.getResolvedAt());
                syncConflictRepository.save(superseded);
                // Handled: keep the sweep below from re-marking it OBSOLETE.
                handled.add(superseded);
            }
            SyncConflictEntity row = SyncConflictEntity.builder()
                    .environmentId(sourceEnvironmentId)
                    .targetEnvironmentId(targetEnvironmentId)
                    .entityType(entityTypeColumn(entry.entityType()))
                    .entityId(entry.targetEntityId())
                    .kind(SyncConflictKind.GITLESS_MERGE_CONFLICT)
                    .status(STATUS_OPEN)
                    .details(details)
                    .build();
            setFingerprint(row, entry);
            matched.add(syncConflictRepository.save(row));
        }
        for (SyncConflictEntity row : live) {
            if (matched.stream().noneMatch(m -> m == row) && handled.stream().noneMatch(h -> h == row)) {
                row.setStatus(STATUS_OBSOLETE);
                row.setResolvedAt(row.getResolvedAt() == null ? now : row.getResolvedAt());
                syncConflictRepository.save(row);
            }
        }
    }

    /**
     * Replaces every CONFLICT entry that has a {@code RESOLVED} row with the same fingerprint by the
     * resolved action: {@code MODIFIED} with the resolved merged content, {@code DELETED},
     * {@code ADDED} (re-create what the target deleted), or nothing at all (the target's side kept).
     * Unresolved conflicts stay CONFLICT.
     */
    public Plan applyResolutions(GitlessDiffResult diff) {
        List<SyncConflictEntity> resolvedRows = liveRows(diff.sourceEnvironmentId(), diff.targetEnvironmentId()).stream()
                .filter(row -> STATUS_RESOLVED.equals(row.getStatus()))
                .toList();
        List<GitlessEntityDiff> entries = new ArrayList<>();
        List<SyncConflictEntity> used = new ArrayList<>();
        for (GitlessEntityDiff entry : diff.entries()) {
            if (entry.action() != GitlessDiffAction.CONFLICT) {
                entries.add(entry);
                continue;
            }
            Optional<SyncConflictEntity> row = resolvedRows.stream()
                    .filter(r -> sameEntity(r, entry) && sameFingerprint(r, entry))
                    .findFirst();
            if (row.isEmpty()) {
                entries.add(entry);
                continue;
            }
            used.add(row.get());
            GitlessEntityDiff resolved = resolvedEntry(entry, row.get().getDetails().path("resolution"));
            if (resolved != null) {
                entries.add(resolved);
            }
        }
        return new Plan(new GitlessDiffResult(diff.sourceEnvironmentId(), diff.targetEnvironmentId(), entries), used);
    }

    /** After a successful merge: the applied resolutions are MERGED, anything else still live is OBSOLETE. */
    public void markMerged(UUID sourceEnvironmentId, UUID targetEnvironmentId, List<SyncConflictEntity> applied) {
        Instant now = Instant.now();
        for (SyncConflictEntity row : liveRows(sourceEnvironmentId, targetEnvironmentId)) {
            boolean wasApplied = applied.stream().anyMatch(a -> Objects.equals(a.getId(), row.getId()));
            row.setStatus(wasApplied ? STATUS_MERGED : STATUS_OBSOLETE);
            if (row.getResolvedAt() == null) {
                row.setResolvedAt(now);
            }
            syncConflictRepository.save(row);
        }
    }

    /**
     * Stores a resolution on a gitless conflict row (OPEN, or RESOLVED to change one's mind).
     *
     * @param strategy {@code keep-source}, {@code keep-target} or {@code fields}
     * @param choices  for {@code fields}: one choice per conflicting path (every path required)
     * @throws IllegalArgumentException for anything the resolution can't express (400)
     */
    public SyncConflictEntity resolve(SyncConflictEntity row, String strategy, List<FieldChoice> choices, String resolvedBy) {
        if (row.getKind() != SyncConflictKind.GITLESS_MERGE_CONFLICT) {
            throw new IllegalArgumentException("Not a gitless merge conflict");
        }
        if (!STATUS_OPEN.equals(row.getStatus()) && !STATUS_RESOLVED.equals(row.getStatus())) {
            throw new IllegalArgumentException("This conflict is no longer open (" + row.getStatus().toLowerCase(Locale.ROOT)
                    + ") — preview the merge again for the current conflicts.");
        }
        String normalized = normalizeStrategy(strategy);
        JsonNode details = row.getDetails();
        boolean keepSourceAllowed = details.path("keepSourceAllowed").asBoolean(true);

        ObjectNode resolution = JsonNodeFactory.instance.objectNode();
        resolution.put("strategy", normalized);
        ObjectNode fieldResolutions = resolution.putObject("fields");
        Map<String, FieldChoice> byPath = new HashMap<>();
        if (choices != null) {
            for (FieldChoice choice : choices) {
                if (choice == null || choice.path() == null) {
                    throw new IllegalArgumentException("Every field choice needs a path");
                }
                byPath.put(choice.path(), choice);
            }
        }
        for (JsonNode field : details.path("fields")) {
            String path = field.path("path").asText();
            String choice = switch (normalized) {
                case KEEP_SOURCE -> CHOICE_SOURCE;
                case KEEP_TARGET -> CHOICE_TARGET;
                default -> {
                    FieldChoice given = byPath.remove(path);
                    if (given == null || given.choice() == null) {
                        throw new IllegalArgumentException("Choose a value for every conflicting field — missing: " + path);
                    }
                    yield given.choice().toUpperCase(Locale.ROOT);
                }
            };
            ObjectNode out = fieldResolutions.putObject(path);
            out.put("choice", choice);
            switch (choice) {
                case CHOICE_SOURCE -> {
                    if (!keepSourceAllowed) {
                        throw new IllegalArgumentException(
                                "The source deleted the target's main agent, which can't be deleted — keep the target's version.");
                    }
                }
                case CHOICE_TARGET -> {
                }
                case CHOICE_CUSTOM -> {
                    if (!field.path("customAllowed").asBoolean(false)) {
                        throw new IllegalArgumentException("'" + path + "' can't take an edited value — keep one side instead.");
                    }
                    JsonNode value = findChoice(choices, path).value();
                    value = value == null || value.isMissingNode() ? NullNode.instance : value;
                    String fieldName = field.path("field").asText();
                    if (UUID_FIELDS.contains(fieldName) && !value.isNull()) {
                        try {
                            UUID.fromString(value.asText());
                        } catch (IllegalArgumentException e) {
                            throw new IllegalArgumentException("'" + path + "' must be an id (UUID) or empty.");
                        }
                    }
                    out.set("value", value);
                }
                default -> throw new IllegalArgumentException("Unknown choice '" + choice + "' for " + path
                        + " — use SOURCE, TARGET or CUSTOM.");
            }
        }
        if (!byPath.isEmpty()) {
            throw new IllegalArgumentException("Not a conflicting field: " + String.join(", ", byPath.keySet()));
        }

        ObjectNode updated = details.deepCopy();
        updated.set("resolution", resolution);
        row.setDetails(updated);
        row.setStatus(STATUS_RESOLVED);
        row.setResolutionStrategy(normalized);
        row.setResolvedBy(resolvedBy);
        row.setResolvedAt(Instant.now());
        return syncConflictRepository.save(row);
    }

    private static FieldChoice findChoice(List<FieldChoice> choices, String path) {
        return choices.stream().filter(c -> c != null && path.equals(c.path())).findFirst()
                .orElse(new FieldChoice(path, CHOICE_CUSTOM, null));
    }

    private static String normalizeStrategy(String strategy) {
        String s = strategy == null ? "" : strategy.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        return switch (s) {
            case KEEP_SOURCE, KEEP_TARGET, FIELDS -> s;
            default -> throw new IllegalArgumentException("A gitless merge conflict is resolved with keep-source, keep-target "
                    + "or fields (a choice per conflicting field) — not '" + strategy + "'.");
        };
    }

    /** {@code null} = nothing to apply (the target's side was kept). */
    GitlessEntityDiff resolvedEntry(GitlessEntityDiff entry, JsonNode resolution) {
        JsonNode fields = resolution.path("fields");
        ConflictKind kind = conflictKind(entry);
        if (kind == ConflictKind.SOURCE_DELETED || kind == ConflictKind.TARGET_DELETED) {
            boolean keepSource = CHOICE_SOURCE.equals(fields.path(GitlessFieldMerge.WHOLE_ENTITY).path("choice").asText());
            if (!keepSource) {
                return null;
            }
            return kind == ConflictKind.SOURCE_DELETED
                    ? new GitlessEntityDiff(entry.entityType(), GitlessDiffAction.DELETED, entry.slug(), entry.targetEntityId(),
                            entry.sourceEntityId(), entry.baseContent(), entry.targetContent(), null)
                    // Re-create the entity the target deleted (a fresh row; the merge base is repointed).
                    : new GitlessEntityDiff(entry.entityType(), GitlessDiffAction.ADDED, entry.slug(), null,
                            entry.sourceEntityId(), entry.baseContent(), null, entry.sourceContent());
        }
        GitlessFieldMerge.Result merge = GitlessFieldMerge.merge(entry.baseContent(), entry.sourceContent(), entry.targetContent());
        Map<String, JsonNode> chosen = new HashMap<>();
        for (GitlessFieldMerge.FieldConflict conflict : merge.conflicts()) {
            JsonNode decision = fields.path(conflict.path());
            String choice = decision.path("choice").asText(CHOICE_TARGET);
            JsonNode value = switch (choice) {
                case CHOICE_SOURCE -> conflict.source();
                case CHOICE_CUSTOM -> {
                    JsonNode custom = decision.path("value");
                    // An emptied relation entry means "no grant / link / edge / source".
                    yield conflict.key() != null && (custom.isMissingNode() || custom.isNull()) ? MissingNode.getInstance() : custom;
                }
                default -> conflict.target();
            };
            chosen.put(conflict.path(), value);
        }
        ObjectNode resolvedContent = GitlessFieldMerge.resolve(merge, chosen);
        if (entry.targetContent() != null && GitlessDiffService.sameContent(resolvedContent, entry.targetContent())) {
            // Every conflict was resolved to the target's side and nothing else merges in —
            // the merge leaves this entity untouched, so it is no change at all (it used to stay a
            // MODIFIED entry with zero changes, counted as "Updates 1 agent" in the preview).
            return null;
        }
        return new GitlessEntityDiff(entry.entityType(), GitlessDiffAction.MODIFIED, entry.slug(), entry.targetEntityId(),
                entry.sourceEntityId(), entry.baseContent(), entry.targetContent(), entry.sourceContent(),
                resolvedContent);
    }

    /** The {@code details} jsonb of a conflict row — also what the conflicts API returns as {@code gitless}. */
    ObjectNode detailsFor(GitlessEntityDiff entry, UUID sourceEnvironmentId, UUID targetEnvironmentId, UUID targetMainAgentId) {
        ConflictKind kind = conflictKind(entry);
        ObjectNode details = JsonNodeFactory.instance.objectNode();
        details.put("sourceEnvironmentId", sourceEnvironmentId.toString());
        details.put("targetEnvironmentId", targetEnvironmentId.toString());
        details.put("entityType", entry.typeLabel());
        details.put("slug", entry.slug());
        details.put("conflictKind", kind.name());
        boolean deletesMainAgent = kind == ConflictKind.SOURCE_DELETED && DefinitionKinds.AGENT.snapshotType().equals(entry.entityType())
                && Objects.equals(entry.targetEntityId(), targetMainAgentId);
        details.put("keepSourceAllowed", !deletesMainAgent);
        ArrayNode fields = details.putArray("fields");
        for (GitlessFieldMerge.FieldConflict conflict : entry.conflicts()) {
            ObjectNode field = fields.addObject();
            field.put("path", conflict.path());
            field.put("field", conflict.field());
            if (conflict.key() == null) {
                field.putNull("key");
            } else {
                field.put("key", conflict.key());
            }
            field.set("base", wire(conflict.base()));
            field.set("source", wire(conflict.source()));
            field.set("target", wire(conflict.target()));
            field.put("customAllowed", !NO_CUSTOM_FIELDS.contains(conflict.field()));
        }
        details.set("baseContent", wire(entry.baseContent()));
        details.set("sourceContent", wire(entry.sourceContent()));
        details.set("targetContent", wire(entry.targetContent()));
        details.putNull("resolution");
        return details;
    }

    /** Pretty JSON of one side's full content, for the conflict detail endpoint. */
    public String prettyContent(JsonNode content) {
        if (content == null || content.isNull() || content.isMissingNode()) {
            return null;
        }
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(content);
        } catch (JsonProcessingException e) {
            return content.toString();
        }
    }

    private static JsonNode wire(JsonNode node) {
        return node == null || node.isMissingNode() ? NullNode.instance : node;
    }

    private List<SyncConflictEntity> liveRows(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        return syncConflictRepository.findByEnvironmentIdAndTargetEnvironmentId(sourceEnvironmentId, targetEnvironmentId).stream()
                .filter(row -> row.getKind() == SyncConflictKind.GITLESS_MERGE_CONFLICT)
                .filter(row -> STATUS_OPEN.equals(row.getStatus()) || STATUS_RESOLVED.equals(row.getStatus()))
                .toList();
    }

    private static boolean sameEntity(SyncConflictEntity row, GitlessEntityDiff entry) {
        return entityTypeColumn(entry.entityType()).equals(row.getEntityType())
                && Objects.equals(row.getEntityId(), entry.targetEntityId());
    }

    private static boolean sameFingerprint(SyncConflictEntity row, GitlessEntityDiff entry) {
        return Objects.equals(row.getBaseSha(), ContentHashes.canonicalHash(entry.baseContent()))
                && Objects.equals(row.getOursSha(), ContentHashes.canonicalHash(entry.sourceContent()))
                && Objects.equals(row.getTheirsSha(), ContentHashes.canonicalHash(entry.targetContent()));
    }

    private static void setFingerprint(SyncConflictEntity row, GitlessEntityDiff entry) {
        row.setBaseSha(ContentHashes.canonicalHash(entry.baseContent()));
        row.setOursSha(ContentHashes.canonicalHash(entry.sourceContent()));
        row.setTheirsSha(ContentHashes.canonicalHash(entry.targetContent()));
    }
}
