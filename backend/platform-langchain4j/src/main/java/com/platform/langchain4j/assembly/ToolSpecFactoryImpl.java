package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Tool;
import com.platform.langchain4j.guard.ToolAccessContext;
import com.platform.langchain4j.guard.ToolAccessGuard;
import com.platform.langchain4j.observability.ToolSecretParamRegistry;
import com.platform.langchain4j.variables.ToolParamBindingResolver;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.service.tool.ToolExecutor;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class ToolSpecFactoryImpl implements ToolSpecFactory {

    private final ApplicationContext applicationContext;
    private final ToolAccessGuard toolAccessGuard;
    private final ToolVariablesPort toolVariablesPort;
    private final ToolSecretParamRegistry toolSecretParamRegistry;
    private final ObjectMapper objectMapper;

    public ToolSpecFactoryImpl(
            ApplicationContext applicationContext, ToolAccessGuard toolAccessGuard, ToolVariablesPort toolVariablesPort,
            ToolSecretParamRegistry toolSecretParamRegistry) {
        this.applicationContext = applicationContext;
        this.toolAccessGuard = toolAccessGuard;
        this.toolVariablesPort = toolVariablesPort;
        this.toolSecretParamRegistry = toolSecretParamRegistry;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ToolSpecification specificationFor(Tool tool) {
        return specificationFor(tool, null, null, null);
    }

    @Override
    public ToolSpecification specificationFor(Tool tool, JsonNode grantParamBindings, JsonNode state, JsonNode vars) {
        return specificationFor(tool, grantParamBindings, state, vars, null);
    }

    @Override
    public ToolSpecification specificationFor(
            Tool tool, JsonNode grantParamBindings, JsonNode state, JsonNode vars, JsonNode system) {
        JsonObjectSchema schema = toJsonObjectSchema(tool.jsonSchema());
        // Effective source per parameter is grant-level override when present, else the tool's own
        // git-backed default — see ToolParamBindingResolver#merge's javadoc ("grant wins per
        // parameter name"). Must match the same merge ToolSpecFactoryImpl.executorFor performs for
        // execution, so a parameter never ends up fillable by the model on one path but bound on the
        // other.
        JsonNode effectiveParamBindings = ToolParamBindingResolver.merge(tool.paramBindings(), grantParamBindings);
        Set<String> hiddenParamNames = ToolParamBindingResolver.nonAgentParamNames(effectiveParamBindings);
        if (!hiddenParamNames.isEmpty()) {
            schema = withoutProperties(schema, hiddenParamNames);
        }
        return ToolSpecification.builder()
                .name(tool.slug())
                .description(descriptionWithTriggerGuidance(tool, state, vars, system))
                .parameters(schema)
                .build();
    }

    /**
     * Folds {@link Tool#triggerGuidance()} into the model-facing description when present, mirroring
     * {@code SubagentEdge.entryCondition}'s "surfaced to the LLM as part of the delegation tool's
     * description" pattern — never replaces {@code description}, only appends to it. Any
     * {@code {{...}}} syntax inside {@code triggerGuidance} is resolved against {@code state}/
     * {@code vars} only (same namespace restriction as agent instructions — a tool's own
     * {@code input} schema doesn't exist yet at spec-build time).
     */
    private static String descriptionWithTriggerGuidance(Tool tool, JsonNode state, JsonNode vars, JsonNode system) {
        String description = tool.description();
        String triggerGuidance = tool.triggerGuidance();
        if (triggerGuidance == null || triggerGuidance.isBlank()) {
            return description;
        }
        String resolvedGuidance = VariableResolver.render(triggerGuidance, null, state, vars, system);
        return (description == null ? "" : description) + "\n\nWhen to use this tool: " + resolvedGuidance;
    }

    @Override
    public ToolExecutor executorFor(Tool tool, ToolAccessContext accessContext) {
        UUID conversationId = accessContext.conversationId();
        ToolExecutor delegate = switch (tool.kind()) {
            case HTTP -> new HttpToolExecutor(tool, objectMapper, toolVariablesPort, conversationId);
            case JAVASCRIPT -> new JsSandboxToolExecutor(tool, objectMapper, toolVariablesPort, conversationId);
            case MCP_SERVER -> new McpToolExecutor(tool);
            case JAVA_BEAN -> new JavaBeanToolExecutor(tool, applicationContext, objectMapper);
            case LANGCHAIN4J_BUILTIN -> throw new UnsupportedOperationException(
                    "TODO: LANGCHAIN4J_BUILTIN is a placeholder tool kind for future built-ins "
                            + "(e.g. web search, code execution) — not needed for Phase 1. Tool: " + tool.slug());
        };
        JsonNode grantParamBindings = accessContext.paramBindingsByToolId() == null
                ? null
                : accessContext.paramBindingsByToolId().get(tool.id());
        JsonNode mergedParamBindings = ToolParamBindingResolver.merge(tool.paramBindings(), grantParamBindings);
        // Recorded regardless of whether it's non-empty, so a tool that previously had secret params
        // (but no longer does, e.g. after an edit) doesn't leave a stale entry for the registry's
        // known tool-name-keyed staleness window to redact against forever — see that class's javadoc.
        toolSecretParamRegistry.register(tool.slug(), ToolParamBindingResolver.secretParamNames(mergedParamBindings));
        if (mergedParamBindings.size() > 0) {
            delegate = new ParamBindingToolExecutor(
                    delegate, mergedParamBindings, toolVariablesPort, tool.environmentId(), conversationId,
                    accessContext.callerInputs(), objectMapper);
        }
        // Outermost (just inside the ACL guard): every sink — the model, SSE, tool-call history,
        // timeline, the exported TOOL span — reads the string this returns, so secret values resolved anywhere
        // below (templates, JS `vars`, SECRET bindings) are scrubbed once, here.
        delegate = new SecretRedactingToolExecutor(delegate, toolVariablesPort, tool.environmentId(), mergedParamBindings);
        return toolAccessGuard.wrap(tool.id(), delegate, accessContext);
    }

    /**
     * Rebuilds {@code schema} with every property (and any {@code required} entry) named in {@code
     * excludedNames} removed — used to hide a non-{@code AGENT}-sourced parameter from what the
     * model sees, at both the tool-level ({@link #specificationFor}) and grant-level ({@code
     * AgentAssemblerImpl.addGrantedTools}) layers. Rebuilds from a fresh {@link JsonObjectSchema.Builder}
     * (rather than {@code schema.toBuilder()}) specifically so the excluded properties are never
     * copied in in the first place, instead of being copied in and then needing to be removed again.
     */
    static JsonObjectSchema withoutProperties(JsonObjectSchema schema, Set<String> excludedNames) {
        if (schema == null || excludedNames == null || excludedNames.isEmpty()) {
            return schema;
        }
        Map<String, JsonSchemaElement> properties = schema.properties();
        List<String> required = schema.required();
        boolean touchesProperties = properties != null && properties.keySet().stream().anyMatch(excludedNames::contains);
        boolean touchesRequired = required != null && required.stream().anyMatch(excludedNames::contains);
        if (!touchesProperties && !touchesRequired) {
            return schema;
        }
        JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
        if (schema.description() != null) {
            builder.description(schema.description());
        }
        if (properties != null) {
            Map<String, JsonSchemaElement> filtered = new LinkedHashMap<>();
            properties.forEach((name, element) -> {
                if (!excludedNames.contains(name)) {
                    filtered.put(name, element);
                }
            });
            builder.addProperties(filtered);
        }
        if (required != null) {
            builder.required(required.stream().filter(name -> !excludedNames.contains(name)).toList());
        }
        if (schema.additionalProperties() != null) {
            builder.additionalProperties(schema.additionalProperties());
        }
        if (schema.definitions() != null && !schema.definitions().isEmpty()) {
            builder.definitions(schema.definitions());
        }
        return builder.build();
    }

    /**
     * Translates a JSON-Schema {@code type: object} node (properties/required + basic
     * string|number|integer|boolean|array|object property types) into a LangChain4j
     * {@link JsonObjectSchema}. Not a general JSON-Schema engine — {@code $ref}, {@code oneOf}/
     * {@code anyOf}/{@code allOf}, and schema composition keywords are not handled; a property with
     * an unrecognized or missing {@code type} falls back to a plain string schema.
     */
    static JsonObjectSchema toJsonObjectSchema(JsonNode schema) {
        JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
        if (schema == null) {
            return builder.build();
        }
        if (schema.hasNonNull("description")) {
            builder.description(schema.get("description").asText());
        }
        JsonNode properties = schema.get("properties");
        if (properties != null && properties.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                builder.addProperty(entry.getKey(), toJsonSchemaElement(entry.getValue()));
            }
        }
        JsonNode required = schema.get("required");
        if (required != null && required.isArray()) {
            List<String> requiredNames = new ArrayList<>();
            required.forEach(node -> requiredNames.add(node.asText()));
            builder.required(requiredNames);
        }
        return builder.build();
    }

    private static JsonSchemaElement toJsonSchemaElement(JsonNode propertySchema) {
        String type = propertySchema.hasNonNull("type") ? propertySchema.get("type").asText() : "string";
        String description = propertySchema.hasNonNull("description") ? propertySchema.get("description").asText() : null;
        return switch (type) {
            case "number" -> {
                JsonNumberSchema.Builder b = JsonNumberSchema.builder();
                if (description != null) b.description(description);
                yield b.build();
            }
            case "integer" -> {
                JsonIntegerSchema.Builder b = JsonIntegerSchema.builder();
                if (description != null) b.description(description);
                yield b.build();
            }
            case "boolean" -> {
                JsonBooleanSchema.Builder b = JsonBooleanSchema.builder();
                if (description != null) b.description(description);
                yield b.build();
            }
            case "array" -> {
                JsonNode items = propertySchema.get("items");
                JsonSchemaElement itemSchema = items != null ? toJsonSchemaElement(items) : JsonStringSchema.builder().build();
                JsonArraySchema.Builder b = JsonArraySchema.builder().items(itemSchema);
                if (description != null) b.description(description);
                yield b.build();
            }
            case "object" -> toJsonObjectSchema(propertySchema);
            default -> {
                JsonStringSchema.Builder b = JsonStringSchema.builder();
                if (description != null) b.description(description);
                yield b.build();
            }
        };
    }
}
