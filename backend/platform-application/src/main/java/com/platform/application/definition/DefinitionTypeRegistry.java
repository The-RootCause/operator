package com.platform.application.definition;

import com.platform.sync.ParsedEntity;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * Every {@link DefinitionType} bean, in {@link DefinitionKinds} order (referenced types first,
 * agents last) — the single list sync, fork, gitless diff/merge, version ids and
 * {@code GET /api/v1/definition-types} iterate.
 */
@Component
public class DefinitionTypeRegistry {

    private final List<DefinitionType> types;

    public DefinitionTypeRegistry(List<DefinitionType> types) {
        List<DefinitionKind> order = DefinitionKinds.all();
        this.types = types.stream()
                .sorted(Comparator.comparingInt(t -> {
                    int i = order.indexOf(t.kind());
                    return i < 0 ? Integer.MAX_VALUE : i;
                }))
                .toList();
    }

    public static DefinitionTypeRegistry of(DefinitionType... types) {
        return new DefinitionTypeRegistry(List.of(types));
    }

    public List<DefinitionType> all() {
        return types;
    }

    public Optional<DefinitionType> forKey(String key) {
        return types.stream().filter(t -> t.key().equals(key)).findFirst();
    }

    public DefinitionType forSnapshotType(String snapshotType) {
        return types.stream().filter(t -> t.snapshotType().equals(snapshotType)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("No definition type " + snapshotType));
    }

    public Optional<DefinitionType> forPath(String path) {
        return DefinitionKinds.forPath(path).flatMap(kind -> forKey(kind.key()));
    }

    public DefinitionType forParsed(ParsedEntity parsed) {
        String key = DefinitionKinds.forParsed(parsed).key();
        return forKey(key).orElseThrow(() -> new NoSuchElementException("No definition type " + key));
    }

    /** The API view of every registered type, in registry order. */
    public List<DefinitionTypeView> views() {
        return types.stream().map(t -> DefinitionTypeView.of(t.kind())).toList();
    }

    /** Index row id by primary file path across every type (an environment-level file maps to the environment id). */
    public Map<String, UUID> idsByPath(UUID environmentId) {
        Map<String, UUID> out = new HashMap<>();
        types.forEach(t -> out.putAll(t.idsByPath(environmentId)));
        return out;
    }
}
