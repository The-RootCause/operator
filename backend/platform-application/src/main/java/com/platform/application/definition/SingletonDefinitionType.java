package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.SingletonDefinitionKind;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The persistence half of an environment-level file ({@link SingletonDefinitionKind}): the rows it
 * declares belong to the environment itself, so its "entity id" is the environment id.
 *
 * <ul>
 *   <li><b>Absent file = not declared</b>: {@link #filePaths} is empty and {@link #deleteByFilePath}
 *       does nothing, so a branch without the file (or a push deleting it) never wipes the
 *       environment's rows.</li>
 *   <li>A synced file is the whole declaration: {@link #apply} makes the rows match it.</li>
 * </ul>
 */
public abstract class SingletonDefinitionType implements DefinitionType {

    protected final ObjectMapper objectMapper;
    private final SingletonDefinitionKind kind;

    protected SingletonDefinitionType(SingletonDefinitionKind kind, ObjectMapper objectMapper) {
        this.kind = kind;
        this.objectMapper = objectMapper;
    }

    @Override
    public SingletonDefinitionKind kind() {
        return kind;
    }

    /** The environment's current declaration as a parsed document, or empty when nothing is declared. */
    public abstract Optional<ParsedEntity> current(UUID environmentId);

    /** Makes the environment's rows match {@code parsed} (the file is the whole declaration). */
    public abstract void apply(UUID environmentId, ParsedEntity parsed);

    /** The canonical document of the environment's declaration, or null when nothing is declared. */
    public Map<String, Object> canonical(UUID environmentId) {
        return current(environmentId).map(p -> kind.toCanonicalMap(p)).orElse(null);
    }

    /** Parses a canonical document (as stored in a snapshot / merged) back into the kind's record. */
    public ParsedEntity fromCanonical(Map<String, Object> canonical, String blobSha) {
        Map<String, Object> raw = new LinkedHashMap<>(canonical);
        raw.remove("slug");
        return kind.parse(kind.path(), raw, blobSha);
    }

    @Override
    public Set<String> filePaths(UUID environmentId) {
        return Set.of();
    }

    @Override
    public boolean deleteByFilePath(UUID environmentId, String filePath) {
        return false;
    }

    @Override
    public Optional<String> filePathOf(UUID entityId) {
        return Optional.of(kind.path());
    }

    @Override
    public void upsert(UUID environmentId, ParsedEntity parsed, String commitSha) {
        apply(environmentId, parsed);
    }

    @Override
    public List<String> versionLines(UUID environmentId) {
        Map<String, Object> canonical = canonical(environmentId);
        if (canonical == null) {
            return List.of();
        }
        return List.of(kind.key() + ":" + environmentId + ":" + sha256(objectMapper.valueToTree(canonical).toString()));
    }

    /** The environment-level file maps to the environment itself (when anything is declared). */
    @Override
    public Map<String, UUID> idsByPath(UUID environmentId) {
        return current(environmentId).isPresent() ? Map.of(kind.path(), environmentId) : Map.of();
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
