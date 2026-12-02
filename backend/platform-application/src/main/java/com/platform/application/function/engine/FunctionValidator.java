package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Structural + semantic validation of a function definition (see docs/functions.md). Collects
 * every problem instead of stopping at the first; unknown keys are ignored.
 */
public final class FunctionValidator {

    static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{0,62}$");
    static final Pattern IDENT = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");
    static final Pattern STEP_ID = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$");
    static final Pattern SECRETS_WORD = Pattern.compile("\\bsecrets\\b");
    static final int MAX_DEFINED_STEPS = 100;
    static final Set<String> PARAM_TYPES = Set.of("string", "number", "integer", "boolean", "object", "array");
    static final Set<String> TRIGGERS = Set.of("transcript.ended", "transcript.timeout", "handoff.ended",
            "conversation.started", "turn.started");
    static final Set<String> STEP_TYPES = Set.of("llm", "if", "switch", "transform", "set_state", "call_tool", "webhook", "end");
    static final Set<String> METHODS = Set.of("POST", "PUT", "PATCH", "GET", "DELETE");

    private static final String SECRETS_NOT_ALLOWED =
            "secrets are only available in webhook url/headers/body and call_tool args";

    private final JsonataEvaluator jsonata;
    private final TemplateRenderer templates;
    private final JsonSchemas schemas;

    public FunctionValidator(JsonataEvaluator jsonata, TemplateRenderer templates) {
        this(jsonata, templates, new JsonSchemas());
    }

    FunctionValidator(JsonataEvaluator jsonata, TemplateRenderer templates, JsonSchemas schemas) {
        this.jsonata = jsonata;
        this.templates = templates;
        this.schemas = schemas;
    }

    public List<FunctionValidationError> validate(JsonNode definition, FunctionValidationContext ctx) {
        List<FunctionValidationError> errors = new ArrayList<>();
        FunctionValidationContext lookups = ctx == null ? FunctionValidationContext.permissive() : ctx;
        if (definition == null || !definition.isObject()) {
            errors.add(new FunctionValidationError("", "definition must be an object"));
            return errors;
        }
        JsonNode slug = definition.get("slug");
        if (slug == null || slug.isNull()) {
            err(errors, "slug", "is required");
        } else if (!slug.isTextual() || !SLUG.matcher(slug.textValue()).matches()) {
            err(errors, "slug", "must match " + SLUG.pattern());
        }
        optionalString(errors, definition, "name", "name");
        optionalString(errors, definition, "description", "description");
        validateParams(errors, definition.get("params"));
        validateTriggers(errors, definition.get("triggers"));

        JsonNode steps = definition.get("steps");
        Set<String> ids = new HashSet<>();
        if (steps == null || !steps.isArray() || steps.isEmpty()) {
            err(errors, "steps", "must be a non-empty array");
        } else {
            if (steps.size() > MAX_DEFINED_STEPS) {
                err(errors, "steps", "at most " + MAX_DEFINED_STEPS + " steps may be defined");
            }
            for (int i = 0; i < steps.size(); i++) {
                JsonNode id = steps.get(i).get("id");
                if (id != null && id.isTextual() && !ids.add(id.textValue())) {
                    err(errors, "steps[" + i + "].id", "duplicate step id '" + id.textValue() + "'");
                }
            }
            for (int i = 0; i < steps.size(); i++) {
                validateStep(errors, steps.get(i), "steps[" + i + "]", ids, lookups);
            }
        }
        JsonNode start = definition.get("startStepId");
        if (start != null && !start.isNull()) {
            reference(errors, start, "startStepId", ids);
        }
        return errors;
    }

    // ---------------------------------------------------------------- params / triggers

    private void validateParams(List<FunctionValidationError> errors, JsonNode params) {
        if (params == null || params.isNull()) {
            return;
        }
        if (!params.isObject()) {
            err(errors, "params", "must be an object");
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> it = params.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String path = "params." + e.getKey();
            if (!IDENT.matcher(e.getKey()).matches()) {
                err(errors, path, "parameter name must match " + IDENT.pattern());
            }
            JsonNode p = e.getValue();
            if (!p.isObject()) {
                err(errors, path, "must be an object");
                continue;
            }
            JsonNode type = p.get("type");
            boolean typeOk = type != null && type.isTextual() && PARAM_TYPES.contains(type.textValue());
            if (!typeOk) {
                err(errors, path + ".type", "must be one of string|number|integer|boolean|object|array");
            }
            JsonNode required = p.get("required");
            if (required != null && !required.isNull() && !required.isBoolean()) {
                err(errors, path + ".required", "must be a boolean");
            }
            optionalString(errors, p, "description", path + ".description");
            JsonNode def = p.get("default");
            if (typeOk && def != null && !def.isNull() && !FunctionEngine.matchesType(type.textValue(), def)) {
                err(errors, path + ".default", "must be of type " + type.textValue());
            }
        }
    }

    private void validateTriggers(List<FunctionValidationError> errors, JsonNode triggers) {
        if (triggers == null || triggers.isNull()) {
            return;
        }
        if (!triggers.isArray()) {
            err(errors, "triggers", "must be an array");
            return;
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < triggers.size(); i++) {
            JsonNode t = triggers.get(i);
            String path = "triggers[" + i + "]";
            if (!t.isObject()) {
                err(errors, path, "must be an object");
                continue;
            }
            JsonNode on = t.get("on");
            if (on == null || !on.isTextual() || !TRIGGERS.contains(on.textValue())) {
                err(errors, path + ".on", "must be one of transcript.ended|transcript.timeout|handoff.ended|conversation.started|turn.started");
            } else if (!seen.add(on.textValue())) {
                err(errors, path + ".on", "duplicate trigger '" + on.textValue() + "'");
            }
            JsonNode when = t.get("when");
            if (when != null && !when.isNull()) {
                expression(errors, when, path + ".when", false);
            }
        }
    }

    // ---------------------------------------------------------------- steps

    private void validateStep(List<FunctionValidationError> errors, JsonNode step, String path, Set<String> ids,
                              FunctionValidationContext ctx) {
        if (!step.isObject()) {
            err(errors, path, "must be an object");
            return;
        }
        JsonNode id = step.get("id");
        if (id == null || id.isNull()) {
            err(errors, path + ".id", "is required");
        } else if (!id.isTextual() || !STEP_ID.matcher(id.textValue()).matches()) {
            err(errors, path + ".id", "must match " + STEP_ID.pattern());
        }
        JsonNode typeNode = step.get("type");
        String type = typeNode != null && typeNode.isTextual() ? typeNode.textValue() : null;
        if (type == null) {
            err(errors, path + ".type", "is required");
            return;
        }
        if (!STEP_TYPES.contains(type)) {
            err(errors, path + ".type", "unknown step type '" + type + "'");
            return;
        }
        if (!type.equals("if") && !type.equals("switch") && !type.equals("end")) {
            optionalReference(errors, step, "next", path, ids);
        }
        switch (type) {
            case "llm" -> validateLlm(errors, step, path, ctx);
            case "if" -> {
                if (required(errors, step, "when", path)) {
                    expression(errors, step.get("when"), path + ".when", false);
                }
                if (required(errors, step, "then", path)) {
                    reference(errors, step.get("then"), path + ".then", ids);
                }
                optionalReference(errors, step, "else", path, ids);
            }
            case "switch" -> {
                JsonNode cases = step.get("cases");
                if (cases == null || !cases.isArray() || cases.isEmpty()) {
                    err(errors, path + ".cases", "must be a non-empty array");
                } else {
                    for (int i = 0; i < cases.size(); i++) {
                        JsonNode c = cases.get(i);
                        String cp = path + ".cases[" + i + "]";
                        if (!c.isObject()) {
                            err(errors, cp, "must be an object");
                            continue;
                        }
                        if (required(errors, c, "when", cp)) {
                            expression(errors, c.get("when"), cp + ".when", false);
                        }
                        if (required(errors, c, "next", cp)) {
                            reference(errors, c.get("next"), cp + ".next", ids);
                        }
                    }
                }
                optionalReference(errors, step, "default", path, ids);
            }
            case "transform" -> {
                if (required(errors, step, "expression", path)) {
                    expression(errors, step.get("expression"), path + ".expression", false);
                }
            }
            case "set_state" -> {
                JsonNode values = step.get("values");
                if (values == null || !values.isObject()) {
                    err(errors, path + ".values", "must be an object");
                } else {
                    values.fieldNames().forEachRemaining(k -> {
                        if (!IDENT.matcher(k).matches()) {
                            err(errors, path + ".values." + k, "state key must match " + IDENT.pattern());
                        }
                    });
                    template(errors, values, path + ".values", false);
                }
            }
            case "call_tool" -> {
                JsonNode tool = step.get("tool");
                if (tool == null || !tool.isTextual() || tool.textValue().isBlank()) {
                    err(errors, path + ".tool", "is required");
                } else if (!ctx.toolExists(tool.textValue())) {
                    err(errors, path + ".tool", "tool '" + tool.textValue() + "' not found in this environment");
                }
                JsonNode args = step.get("args");
                if (args != null && !args.isNull()) {
                    if (!args.isObject()) {
                        err(errors, path + ".args", "must be an object");
                    } else {
                        template(errors, args, path + ".args", true);
                    }
                }
            }
            case "webhook" -> {
                JsonNode url = step.get("url");
                if (url == null || !url.isTextual() || url.textValue().isBlank()) {
                    err(errors, path + ".url", "is required");
                } else {
                    template(errors, url, path + ".url", true);
                }
                JsonNode method = step.get("method");
                if (method != null && !method.isNull()
                        && (!method.isTextual() || !METHODS.contains(method.textValue().toUpperCase()))) {
                    err(errors, path + ".method", "must be one of POST|PUT|PATCH|GET|DELETE");
                }
                JsonNode headers = step.get("headers");
                if (headers != null && !headers.isNull()) {
                    if (!headers.isObject()) {
                        err(errors, path + ".headers", "must be an object");
                    } else {
                        headers.fields().forEachRemaining(h -> {
                            if (!h.getValue().isTextual()) {
                                err(errors, path + ".headers." + h.getKey(), "must be a string");
                            }
                        });
                        template(errors, headers, path + ".headers", true);
                    }
                }
                JsonNode body = step.get("body");
                if (body != null && !body.isNull()) {
                    template(errors, body, path + ".body", true);
                }
            }
            case "end" -> {
                JsonNode output = step.get("output");
                if (output != null && !output.isNull()) {
                    template(errors, output, path + ".output", false);
                }
            }
            default -> { }
        }
    }

    private void validateLlm(List<FunctionValidationError> errors, JsonNode step, String path,
                             FunctionValidationContext ctx) {
        JsonNode model = step.get("modelConfig");
        if (model == null || !model.isTextual() || model.textValue().isBlank()) {
            err(errors, path + ".modelConfig", "is required");
        } else {
            switch (ctx.modelConfig(model.textValue())) {
                case NOT_FOUND -> err(errors, path + ".modelConfig", "model config '" + model.textValue() + "' not found");
                case NOT_A_CHAT_MODEL -> err(errors, path + ".modelConfig",
                        "model config '" + model.textValue() + "' is not a chat model (it is an embedding model)");
                case CHAT_MODEL -> { }
            }
        }
        JsonNode prompt = step.get("prompt");
        if (prompt == null || !prompt.isTextual() || prompt.textValue().isBlank()) {
            err(errors, path + ".prompt", "is required (string)");
        } else {
            template(errors, prompt, path + ".prompt", false);
        }
        JsonNode system = step.get("system");
        if (system != null && !system.isNull()) {
            if (!system.isTextual()) {
                err(errors, path + ".system", "must be a string");
            } else {
                template(errors, system, path + ".system", false);
            }
        }
        JsonNode temperature = step.get("temperature");
        if (temperature != null && !temperature.isNull()
                && (!temperature.isNumber() || temperature.doubleValue() < 0 || temperature.doubleValue() > 2)) {
            err(errors, path + ".temperature", "must be a number between 0 and 2");
        }
        JsonNode maxTokens = step.get("maxTokens");
        if (maxTokens != null && !maxTokens.isNull()
                && (!isInteger(maxTokens) || maxTokens.asLong() <= 0 || maxTokens.asLong() > Integer.MAX_VALUE)) {
            err(errors, path + ".maxTokens", "must be a positive integer");
        }
        JsonNode output = step.get("output");
        if (output == null || output.isNull()) {
            return;
        }
        if (!output.isObject()) {
            err(errors, path + ".output", "must be an object");
            return;
        }
        JsonNode retries = output.get("retries");
        if (retries != null && !retries.isNull()
                && (!isInteger(retries) || retries.asInt() < 0 || retries.asInt() > 3)) {
            err(errors, path + ".output.retries", "must be an integer between 0 and 3");
        }
        JsonNode schema = output.get("schema");
        if (schema != null && !schema.isNull()) {
            String sp = path + ".output.schema";
            if (!schema.isObject()) {
                err(errors, sp, "must be a JSON Schema object");
            } else {
                JsonNode rootType = schema.get("type");
                if (rootType == null || !rootType.isTextual() || !"object".equals(rootType.textValue())) {
                    err(errors, sp + ".type", "the root schema must have type: object");
                }
                for (String problem : schemas.metaValidate(schema)) {
                    err(errors, sp, "invalid JSON Schema: " + problem);
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private void expression(List<FunctionValidationError> errors, JsonNode node, String path, boolean secretsAllowed) {
        if (!node.isTextual() || node.textValue().isBlank()) {
            err(errors, path, "must be a JSONata expression string");
            return;
        }
        try {
            jsonata.compile(node.textValue());
        } catch (FunctionExpressionException e) {
            err(errors, path, e.getMessage());
            return;
        }
        if (!secretsAllowed && SECRETS_WORD.matcher(node.textValue()).find()) {
            err(errors, path, SECRETS_NOT_ALLOWED);
        }
    }

    private void template(List<FunctionValidationError> errors, JsonNode node, String path, boolean secretsAllowed) {
        try {
            templates.compile(node);
        } catch (FunctionExpressionException e) {
            err(errors, path, e.getMessage());
            return;
        }
        if (!secretsAllowed) {
            for (String expr : TemplateRenderer.expressions(node)) {
                if (SECRETS_WORD.matcher(expr).find()) {
                    err(errors, path, SECRETS_NOT_ALLOWED);
                    return;
                }
            }
        }
    }

    private static boolean required(List<FunctionValidationError> errors, JsonNode obj, String field, String path) {
        JsonNode v = obj.get(field);
        if (v == null || v.isNull() || (v.isTextual() && v.textValue().isBlank())) {
            err(errors, path + "." + field, "is required");
            return false;
        }
        return true;
    }

    private static void optionalReference(List<FunctionValidationError> errors, JsonNode step, String field,
                                          String path, Set<String> ids) {
        JsonNode v = step.get(field);
        if (v != null && !v.isNull()) {
            reference(errors, v, path + "." + field, ids);
        }
    }

    private static void reference(List<FunctionValidationError> errors, JsonNode v, String path, Set<String> ids) {
        if (!v.isTextual()) {
            err(errors, path, "must be a step id");
        } else if (!ids.contains(v.textValue())) {
            err(errors, path, "unknown step '" + v.textValue() + "'");
        }
    }

    private static void optionalString(List<FunctionValidationError> errors, JsonNode obj, String field, String path) {
        JsonNode v = obj.get(field);
        if (v != null && !v.isNull() && !v.isTextual()) {
            err(errors, path, "must be a string");
        }
    }

    static boolean isInteger(JsonNode n) {
        return n.isIntegralNumber() || (n.isNumber() && n.doubleValue() == Math.rint(n.doubleValue())
                && Double.isFinite(n.doubleValue()));
    }

    private static void err(List<FunctionValidationError> errors, String path, String message) {
        errors.add(new FunctionValidationError(path, message));
    }
}
