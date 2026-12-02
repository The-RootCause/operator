package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.networknt.schema.resource.AllowSchemaLoader;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * networknt JSON Schema (draft 2020-12 by default) with remote {@code $ref} loading disabled: only
 * the meta-schemas bundled in the jar (mapped to {@code classpath:}) can be loaded, so a
 * user-authored schema can never make the server fetch a URL (SSRF).
 */
final class JsonSchemas {

    private static final String META_2020_12 = "https://json-schema.org/draft/2020-12/schema";
    private static final int CACHE_SIZE = 200;

    private final JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012,
            b -> b.schemaLoaders(l -> l.add(new AllowSchemaLoader(iri -> iri.toString().startsWith("classpath:")))));
    private final JsonSchema metaSchema;
    private final Map<String, JsonSchema> cache = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, JsonSchema> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    JsonSchemas() {
        metaSchema = factory.getSchema(SchemaLocation.of(META_2020_12));
        metaSchema.initializeValidators();
    }

    /** Problems that make {@code schema} unusable as a JSON Schema (empty = valid). */
    List<String> metaValidate(JsonNode schema) {
        Set<ValidationMessage> problems = metaSchema.validate(schema);
        if (!problems.isEmpty()) {
            return problems.stream().map(ValidationMessage::getMessage).sorted().limit(5).toList();
        }
        try {
            compiled(schema);
            return List.of();
        } catch (RuntimeException e) {
            return List.of("schema cannot be compiled (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** Validation errors of {@code instance} against {@code schema} (empty = valid). */
    List<String> validate(JsonNode schema, JsonNode instance) {
        return compiled(schema).validate(instance).stream()
                .map(ValidationMessage::getMessage).sorted().limit(10).toList();
    }

    private JsonSchema compiled(JsonNode schema) {
        String key = schema.toString();
        synchronized (cache) {
            JsonSchema hit = cache.get(key);
            if (hit != null) {
                return hit;
            }
        }
        JsonSchema compiled = factory.getSchema(schema);
        compiled.initializeValidators();
        synchronized (cache) {
            cache.put(key, compiled);
        }
        return compiled;
    }
}
