package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.FunctionDefinition;
import com.platform.persistence.jpa.entity.FunctionEntity;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Small shared helpers over a function definition document (docs/functions.md). */
public final class FunctionDefinitions {

    private FunctionDefinitions() {
    }

    /** {@code triggers[].on} values, de-duplicated, in order. */
    public static ArrayNode triggerTypes(ObjectMapper mapper, JsonNode definition) {
        Set<String> out = new LinkedHashSet<>();
        JsonNode triggers = definition == null ? null : definition.get("triggers");
        if (triggers != null && triggers.isArray()) {
            for (JsonNode t : triggers) {
                JsonNode on = t.get("on");
                if (on != null && on.isTextual()) {
                    out.add(on.asText());
                }
            }
        }
        ArrayNode array = mapper.createArrayNode();
        out.forEach(array::add);
        return array;
    }

    public static String text(JsonNode definition, String field) {
        JsonNode v = definition == null ? null : definition.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    /** Copies the definition, drops the git-only {@code id} and forces {@code slug}. */
    public static ObjectNode normalized(ObjectMapper mapper, JsonNode definition, String slug) {
        ObjectNode copy = definition != null && definition.isObject()
                ? ((ObjectNode) definition).deepCopy() : mapper.createObjectNode();
        copy.remove("id");
        if (slug != null) {
            copy.put("slug", slug);
        }
        return copy;
    }

    /**
     * A copy of the definition with every textual {@code modelConfig} value (a step's model config
     * reference, at any depth) passed through {@code mapper} — ids → slugs when writing
     * function.yaml, slugs → ids when syncing it back (audit #3: portable references).
     */
    public static JsonNode mapModelConfigRefs(JsonNode definition, UnaryOperator<String> mapper) {
        if (definition == null) {
            return null;
        }
        JsonNode copy = definition.deepCopy();
        mapRefs(copy, mapper);
        return copy;
    }

    private static void mapRefs(JsonNode node, UnaryOperator<String> mapper) {
        if (node instanceof ObjectNode object) {
            JsonNode ref = object.get("modelConfig");
            if (ref != null && ref.isTextual()) {
                String mapped = mapper.apply(ref.asText());
                if (mapped != null) {
                    object.put("modelConfig", mapped);
                }
            }
            object.forEach(child -> mapRefs(child, mapper));
        } else if (node != null && node.isArray()) {
            node.forEach(child -> mapRefs(child, mapper));
        }
    }

    /** Applies a definition onto the index row's derived columns. */
    public static void apply(ObjectMapper mapper, FunctionEntity entity, JsonNode definition) {
        entity.setDefinition(definition);
        entity.setName(text(definition, "name"));
        entity.setDescription(text(definition, "description"));
        entity.setTriggerTypes(triggerTypes(mapper, definition));
    }

    public static FunctionDefinition toDomain(FunctionEntity e) {
        List<String> triggers = new ArrayList<>();
        if (e.getTriggerTypes() != null) {
            e.getTriggerTypes().forEach(n -> triggers.add(n.asText()));
        }
        return new FunctionDefinition(e.getId(), e.getEnvironmentId(), e.getSlug(), e.getFilePath(), e.getName(),
                e.getDescription(), e.getDefinition(), List.copyOf(triggers), e.getSourceCommitSha(),
                e.getSourceBlobSha(), e.getSyncStatus(), e.getUpdatedAt(), e.getPendingPrUrl());
    }
}
