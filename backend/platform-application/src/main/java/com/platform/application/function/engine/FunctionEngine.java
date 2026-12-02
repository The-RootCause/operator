package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes a function definition (docs/functions.md) step by step against {@link FunctionPorts}.
 *
 * <p>Stateless apart from compiled-expression/schema caches: one instance is shared by all
 * concurrent runs. {@link #run} never throws for definition or runtime problems; it returns a
 * FAILED {@link FunctionRunOutcome} whose error is user-safe (port exception messages are only
 * passed through for {@link IllegalArgumentException} and {@link FunctionExpressionException}).
 *
 * <p>Secrets: {@code secrets.<KEY>} is resolved lazily, only while rendering webhook
 * url/headers/body and call_tool args, and only for the keys those templates reference. Every
 * resolved value is replaced by {@value #REDACTED} in step traces, in what later steps see as
 * {@code steps.<id>}, in the run output and in error messages.
 */
public final class FunctionEngine {

    static final String REDACTED = "[redacted]";
    private static final Pattern SECRET_REF = Pattern.compile("\\bsecrets\\.([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern SENSITIVE_HEADER =
            Pattern.compile("authorization|token|key|secret|cookie", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCE = Pattern.compile("```[a-zA-Z0-9_-]*\\s*(.*?)```", Pattern.DOTALL);
    private static final int MAX_ERROR_LIST = 5;

    private final JsonataEvaluator jsonata;
    private final TemplateRenderer templates;
    private final FunctionLimits limits;
    private final ObjectMapper mapper;
    private final JsonSchemas schemas = new JsonSchemas();
    private final FunctionValidator validator;

    public FunctionEngine(JsonataEvaluator jsonata, TemplateRenderer templates, FunctionLimits limits,
                          ObjectMapper mapper) {
        this.jsonata = jsonata;
        this.templates = templates;
        this.limits = limits == null ? FunctionLimits.defaults() : limits;
        this.mapper = mapper == null ? new ObjectMapper() : mapper;
        this.validator = new FunctionValidator(jsonata, templates, schemas);
    }

    // =================================================================== public API

    public FunctionRunOutcome run(FunctionRunInput input, FunctionPorts ports) {
        List<StepTrace> traces = new ArrayList<>();
        Set<String> secretValues = new LinkedHashSet<>();
        JsonNode params = null;
        try {
            List<FunctionValidationError> errors =
                    validator.validate(input.definition(), FunctionValidationContext.permissive());
            if (!errors.isEmpty()) {
                String more = errors.size() > 1 ? " (+" + (errors.size() - 1) + " more)" : "";
                return new FunctionRunOutcome(false, null, null, traces, "invalid definition: " + errors.get(0) + more);
            }
            try {
                params = applyParams(input.definition(), input.params());
            } catch (IllegalArgumentException e) {
                return new FunctionRunOutcome(false, null, null, traces, e.getMessage());
            }
            Run run = new Run(input, ports, buildContext(input, params), secretValues, traces);
            Result result = run.execute();
            List<StepTrace> redacted = redactTraces(traces, secretValues);
            return new FunctionRunOutcome(result.error == null,
                    result.error == null ? redact(result.output, secretValues) : null,
                    params, redacted, result.error == null ? null : redactString(result.error, secretValues));
        } catch (RuntimeException e) {
            return new FunctionRunOutcome(false, null, params, redactTraces(traces, secretValues),
                    "internal error (" + e.getClass().getSimpleName() + ")");
        }
    }

    /**
     * Validates raw caller params against {@code definition.params} and applies defaults.
     *
     * @throws IllegalArgumentException with a message like {@code params.x: is required}
     */
    public JsonNode applyParams(JsonNode definition, JsonNode rawParams) {
        ObjectNode out = mapper.createObjectNode();
        if (rawParams != null && !rawParams.isNull() && !rawParams.isMissingNode() && !rawParams.isObject()) {
            throw new IllegalArgumentException("params: must be an object");
        }
        JsonNode declared = definition == null ? null : definition.get("params");
        Map<String, JsonNode> raw = new LinkedHashMap<>();
        if (rawParams != null && rawParams.isObject()) {
            rawParams.fields().forEachRemaining(e -> raw.put(e.getKey(), e.getValue()));
        }
        if (declared != null && declared.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = declared.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String name = e.getKey();
                JsonNode spec = e.getValue();
                String type = spec.path("type").asText("string");
                JsonNode value = raw.remove(name);
                if (value != null && !value.isNull()) {
                    if (!matchesType(type, value)) {
                        throw new IllegalArgumentException("params." + name + ": must be of type " + type);
                    }
                    out.set(name, "integer".equals(type) ? JsonataEvaluator.numberNode(value.numberValue()) : value.deepCopy());
                } else if (spec.hasNonNull("default")) {
                    out.set(name, spec.get("default").deepCopy());
                } else if (spec.path("required").asBoolean(false)) {
                    throw new IllegalArgumentException("params." + name + ": is required");
                }
            }
        }
        if (!raw.isEmpty()) {
            throw new IllegalArgumentException("params." + raw.keySet().iterator().next() + ": unknown parameter");
        }
        return out;
    }

    /** {@code when} blank/null = true. Throws {@link FunctionExpressionException} if the guard fails to evaluate. */
    public boolean evaluateTriggerGuard(String when, JsonNode context) {
        if (when == null || when.isBlank()) {
            return true;
        }
        return jsonata.evaluateBoolean(when, context);
    }

    /** {@code {transcript, state, params, trigger:{type,reason}, steps:{}, system:{}}}; transcript.text truncated from the start. */
    public JsonNode buildContext(FunctionRunInput input, JsonNode validatedParams) {
        ObjectNode ctx = mapper.createObjectNode();
        JsonNode transcript = input.transcript();
        if (transcript == null || transcript.isNull() || transcript.isMissingNode()) {
            ctx.putNull("transcript");
        } else if (transcript.isObject() && transcript.path("text").isTextual()
                && transcript.get("text").textValue().length() > limits.maxTranscriptChars()) {
            String text = transcript.get("text").textValue();
            ObjectNode copy = mapper.createObjectNode();
            copy.setAll((ObjectNode) transcript);
            copy.put("text", text.substring(text.length() - limits.maxTranscriptChars()));
            ctx.set("transcript", copy);
        } else {
            ctx.set("transcript", transcript);
        }
        JsonNode state = input.state();
        ctx.set("state", state != null && state.isObject() ? state : mapper.createObjectNode());
        ctx.set("params", validatedParams != null && validatedParams.isObject() ? validatedParams : mapper.createObjectNode());
        ObjectNode trigger = ctx.putObject("trigger");
        trigger.put("type", input.triggerType() == null ? "manual" : input.triggerType());
        if (input.triggerReason() == null) {
            trigger.putNull("reason");
        } else {
            trigger.put("reason", input.triggerReason());
        }
        ctx.putObject("steps");
        // Read-only, computed per run (never written back to state).
        JsonNode system = input.system();
        ctx.set("system", system != null && system.isObject() ? system.deepCopy() : mapper.createObjectNode());
        return ctx;
    }

    static boolean matchesType(String type, JsonNode value) {
        return switch (type) {
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isNumber() && FunctionValidator.isInteger(value);
            case "boolean" -> value.isBoolean();
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            default -> false;
        };
    }

    // =================================================================== one run

    private record Result(JsonNode output, String error) {}

    /** A step failure whose message is already user-safe. */
    private static final class StepFailure extends RuntimeException {
        StepFailure(String message) {
            super(message, null, false, false);
        }
    }

    /** Mutable per-step record, so a failure keeps whatever input/output was already known. */
    private static final class StepRecord {
        JsonNode input;
        JsonNode output;
        StepUsage usage;
        StepStatus status = StepStatus.SUCCEEDED;
        String error;
        String next;
        boolean branch;
        boolean terminal;
    }

    private final class Run {
        private final FunctionRunInput input;
        private final FunctionPorts ports;
        private final ObjectNode ctx;
        private final Set<String> secretValues;
        private final List<StepTrace> traces;
        private final boolean dry;

        Run(FunctionRunInput input, FunctionPorts ports, JsonNode ctx, Set<String> secretValues, List<StepTrace> traces) {
            this.input = input;
            this.ports = ports;
            this.ctx = (ObjectNode) ctx;
            this.secretValues = secretValues;
            this.traces = traces;
            this.dry = input.dryRun() && !input.sideEffects();
        }

        Result execute() {
            JsonNode steps = input.definition().get("steps");
            Map<String, JsonNode> byId = new HashMap<>();
            for (JsonNode s : steps) {
                byId.put(s.get("id").textValue(), s);
            }
            JsonNode start = input.definition().get("startStepId");
            String current = start != null && start.isTextual() ? start.textValue() : steps.get(0).get("id").textValue();
            Instant deadline = Instant.now().plus(limits.runTimeout());
            JsonNode lastOutput = NullNode.getInstance();
            int executed = 0;
            while (current != null) {
                if (Instant.now().isAfter(deadline)) {
                    return new Result(null, "run timed out");
                }
                if (executed >= limits.maxSteps()) {
                    return new Result(null, "step limit exceeded (" + limits.maxSteps() + ")");
                }
                executed++;
                JsonNode step = byId.get(current);
                String type = step.get("type").textValue();
                Instant started = Instant.now();
                StepRecord rec = new StepRecord();
                try {
                    executeStep(step, type, rec, lastOutput);
                } catch (RuntimeException e) {
                    rec.status = StepStatus.FAILED;
                    rec.error = sanitize(type, e);
                }
                rec.input = redact(rec.input, secretValues);
                rec.output = redact(rec.output, secretValues);
                Instant finished = Instant.now();
                traces.add(new StepTrace(current, type, rec.status, started, finished,
                        Duration.between(started, finished).toMillis(), rec.input, rec.output,
                        rec.error == null ? null : redactString(rec.error, secretValues), rec.usage));
                if (rec.status == StepStatus.FAILED) {
                    return new Result(null, "step " + current + ": " + rec.error);
                }
                JsonNode out = rec.output == null ? NullNode.getInstance() : rec.output;
                ((ObjectNode) ctx.get("steps")).set(current, out);
                if (rec.terminal) {
                    return new Result(out, null);
                }
                if (!rec.branch) {
                    lastOutput = out;
                }
                current = rec.next;
            }
            return new Result(lastOutput, null);
        }

        private void executeStep(JsonNode step, String type, StepRecord rec, JsonNode lastOutput) {
            switch (type) {
                case "llm" -> llm(step, rec);
                case "if" -> {
                    String when = step.get("when").textValue();
                    rec.input = mapper.createObjectNode().put("when", when);
                    boolean matched = jsonata.evaluateBoolean(when, ctx);
                    rec.output = mapper.createObjectNode().put("matched", matched);
                    rec.branch = true;
                    rec.next = text(step, matched ? "then" : "else");
                }
                case "switch" -> {
                    ArrayNode whens = mapper.createArrayNode();
                    JsonNode cases = step.get("cases");
                    cases.forEach(c -> whens.add(c.get("when").textValue()));
                    rec.input = mapper.createObjectNode().set("cases", whens);
                    rec.branch = true;
                    ObjectNode out = mapper.createObjectNode();
                    rec.output = out;
                    for (int i = 0; i < cases.size(); i++) {
                        if (jsonata.evaluateBoolean(cases.get(i).get("when").textValue(), ctx)) {
                            out.put("matched", String.valueOf(i));
                            rec.next = cases.get(i).get("next").textValue();
                            return;
                        }
                    }
                    rec.next = text(step, "default");
                    if (rec.next != null) {
                        out.put("matched", "default");
                    } else {
                        out.putNull("matched");
                    }
                }
                case "transform" -> {
                    String expression = step.get("expression").textValue();
                    rec.input = mapper.createObjectNode().put("expression", expression);
                    rec.output = jsonata.evaluate(expression, ctx);
                    rec.next = text(step, "next");
                }
                case "set_state" -> setState(step, rec);
                case "call_tool" -> callTool(step, rec);
                case "webhook" -> webhook(step, rec);
                case "end" -> {
                    JsonNode output = step.get("output");
                    rec.input = NullNode.getInstance();
                    rec.output = output == null || output.isNull() ? lastOutput : templates.render(output, ctx);
                    rec.terminal = true;
                }
                default -> throw new StepFailure("unknown step type '" + type + "'");
            }
        }

        // ------------------------------------------------------------- llm

        private void llm(JsonNode step, StepRecord rec) {
            ObjectNode tpl = mapper.createObjectNode();
            tpl.set("prompt", step.get("prompt"));
            if (step.hasNonNull("system")) {
                tpl.set("system", step.get("system"));
            }
            JsonNode rendered = templates.render(tpl, ctx);
            String prompt = TemplateRenderer.stringify(rendered.get("prompt"));
            String system = rendered.hasNonNull("system") ? TemplateRenderer.stringify(rendered.get("system")) : null;
            String model = step.get("modelConfig").textValue();
            ObjectNode in = mapper.createObjectNode();
            in.put("prompt", prompt);
            in.put("system", system);
            in.put("model", model);
            rec.input = in;
            rec.next = text(step, "next");

            JsonNode output = step.path("output");
            JsonNode schema = output.hasNonNull("schema") ? output.get("schema") : null;
            int retries = output.hasNonNull("retries") ? output.get("retries").asInt() : 1;
            Double temperature = step.hasNonNull("temperature") ? step.get("temperature").doubleValue() : null;
            Integer maxTokens = step.hasNonNull("maxTokens") ? step.get("maxTokens").intValue() : null;

            List<FunctionLlmPort.Message> messages = new ArrayList<>();
            String systemText = system;
            if (schema != null) {
                String instruction = "Reply with only a JSON object that conforms to the following JSON Schema. "
                        + "Do not add any text before or after the JSON.\nJSON Schema:\n" + schema;
                systemText = system == null || system.isBlank() ? instruction : system + "\n\n" + instruction;
            }
            if (systemText != null) {
                messages.add(new FunctionLlmPort.Message("system", systemText));
            }
            messages.add(new FunctionLlmPort.Message("user", prompt));

            int attempts = schema == null ? 1 : retries + 1;
            int inTokens = 0;
            int outTokens = 0;
            boolean anyUsage = false;
            List<String> problems = List.of();
            try {
                for (int attempt = 1; attempt <= attempts; attempt++) {
                    FunctionLlmPort.Response resp = ports.llm().complete(new FunctionLlmPort.Request(
                            input.environmentId(), model, List.copyOf(messages), temperature, maxTokens, schema,
                            step.get("id").textValue()));
                    String reply = resp == null || resp.text() == null ? "" : resp.text();
                    if (resp != null && (resp.inputTokens() != null || resp.outputTokens() != null)) {
                        anyUsage = true;
                        inTokens += resp.inputTokens() == null ? 0 : resp.inputTokens();
                        outTokens += resp.outputTokens() == null ? 0 : resp.outputTokens();
                    }
                    if (schema == null) {
                        rec.output = TextNode.valueOf(reply);
                        return;
                    }
                    JsonNode parsed = extractJson(reply);
                    problems = parsed == null ? List.of("reply is not valid JSON") : schemas.validate(schema, parsed);
                    if (problems.isEmpty()) {
                        rec.output = parsed;
                        return;
                    }
                    rec.output = TextNode.valueOf(reply);
                    messages.add(new FunctionLlmPort.Message("assistant", reply));
                    messages.add(new FunctionLlmPort.Message("user",
                            "Your previous reply did not match the required JSON Schema: " + String.join("; ", problems)
                                    + ". Reply again with only the corrected JSON object."));
                }
                throw new StepFailure("model output did not match output.schema: " + String.join("; ", problems));
            } finally {
                rec.usage = anyUsage ? new StepUsage(inTokens, outTokens) : null;
            }
        }

        // ------------------------------------------------------------- side-effect steps

        private void setState(JsonNode step, StepRecord rec) {
            JsonNode values = templates.render(step.get("values"), ctx);
            rec.input = values;
            rec.next = text(step, "next");
            if (dry) {
                ObjectNode merged = mapper.createObjectNode();
                merged.setAll((ObjectNode) ctx.get("state"));
                values.fields().forEachRemaining(e -> {
                    if (e.getValue().isNull()) {
                        merged.remove(e.getKey());
                    } else {
                        merged.set(e.getKey(), e.getValue());
                    }
                });
                ctx.set("state", merged);
                rec.status = StepStatus.DRY;
                rec.output = values;
                return;
            }
            if (input.conversationId() == null) {
                throw new StepFailure("set_state needs a transcript");
            }
            JsonNode merged = ports.state().merge(input.conversationId(), input.environmentId(), values, input.actor());
            JsonNode state = merged != null && merged.isObject() ? merged : ctx.get("state");
            ctx.set("state", state);
            rec.output = state;
        }

        private void callTool(JsonNode step, StepRecord rec) {
            String tool = step.get("tool").textValue();
            JsonNode argsTpl = step.hasNonNull("args") ? step.get("args") : mapper.createObjectNode();
            rec.next = text(step, "next");
            JsonNode args = templates.render(argsTpl, withSecrets(argsTpl));
            ObjectNode in = mapper.createObjectNode();
            in.put("tool", tool);
            in.set("args", args);
            rec.input = in;
            if (!args.isObject()) {
                throw new StepFailure("call_tool args must render to an object");
            }
            if (dry) {
                rec.status = StepStatus.DRY;
                rec.output = redact(in, secretValues);
                return;
            }
            JsonNode result = ports.tools().call(input.environmentId(), input.conversationId(), tool, args);
            rec.output = result == null ? NullNode.getInstance() : result;
        }

        private void webhook(JsonNode step, StepRecord rec) {
            ObjectNode tpl = mapper.createObjectNode();
            tpl.set("url", step.get("url"));
            if (step.hasNonNull("headers")) {
                tpl.set("headers", step.get("headers"));
            }
            if (step.hasNonNull("body")) {
                tpl.set("body", step.get("body"));
            }
            String method = step.hasNonNull("method") ? step.get("method").textValue().toUpperCase() : "POST";
            rec.next = text(step, "next");
            JsonNode rendered = templates.render(tpl, withSecrets(tpl));
            String url = TemplateRenderer.stringify(rendered.get("url")).trim();
            Map<String, String> headers = new LinkedHashMap<>();
            ObjectNode traceHeaders = mapper.createObjectNode();
            if (rendered.hasNonNull("headers")) {
                rendered.get("headers").fields().forEachRemaining(h -> {
                    if (!h.getValue().isNull()) {
                        String v = TemplateRenderer.stringify(h.getValue());
                        headers.put(h.getKey(), v);
                        traceHeaders.put(h.getKey(), SENSITIVE_HEADER.matcher(h.getKey()).find() ? REDACTED : v);
                    }
                });
            }
            JsonNode body = rendered.hasNonNull("body") ? rendered.get("body") : NullNode.getInstance();
            ObjectNode in = mapper.createObjectNode();
            in.put("method", method);
            in.put("url", url);
            in.set("headers", traceHeaders);
            in.set("body", body);
            rec.input = in;
            if (url.isEmpty()) {
                throw new StepFailure("webhook url rendered to an empty value");
            }
            if (dry) {
                rec.status = StepStatus.DRY;
                rec.output = redact(in, secretValues);
                return;
            }
            FunctionWebhookPort.Response resp = ports.webhooks().send(method, url, headers, body);
            ObjectNode out = mapper.createObjectNode();
            out.put("status", resp.status());
            out.set("body", resp.body() == null ? NullNode.getInstance() : resp.body());
            rec.output = out;
            if (resp.status() >= 400) {
                throw new StepFailure("webhook returned " + resp.status());
            }
        }

        /** The context plus a {@code secrets} object holding only the keys {@code template} references. */
        private JsonNode withSecrets(JsonNode template) {
            Set<String> keys = new LinkedHashSet<>();
            for (String expr : TemplateRenderer.expressions(template)) {
                Matcher m = SECRET_REF.matcher(expr);
                while (m.find()) {
                    keys.add(m.group(1));
                }
            }
            if (keys.isEmpty()) {
                return ctx;
            }
            ObjectNode secrets = mapper.createObjectNode();
            for (String key : keys) {
                Optional<String> value = ports.secrets() == null ? Optional.empty()
                        : ports.secrets().resolve(input.environmentId(), key);
                if (value == null || value.isEmpty()) {
                    throw new StepFailure("secret '" + key + "' is not defined");
                }
                if (!value.get().isEmpty()) {
                    secretValues.add(value.get());
                }
                secrets.put(key, value.get());
            }
            ObjectNode copy = mapper.createObjectNode();
            copy.setAll(ctx);
            copy.set("secrets", secrets);
            return copy;
        }
    }

    // =================================================================== helpers

    private static String text(JsonNode step, String field) {
        JsonNode v = step.get(field);
        return v != null && v.isTextual() ? v.textValue() : null;
    }

    private static String sanitize(String type, RuntimeException e) {
        if (e instanceof StepFailure || e instanceof IllegalArgumentException || e instanceof FunctionExpressionException) {
            String m = e.getMessage();
            if (m != null && !m.isBlank()) {
                return m.length() > 500 ? m.substring(0, 500) + "..." : m;
            }
        }
        return type + " step failed (" + e.getClass().getSimpleName() + ")";
    }

    /** Pulls a JSON value out of a model reply: ```json fences, the whole text, or the first balanced {...}. */
    JsonNode extractJson(String reply) {
        if (reply == null) {
            return null;
        }
        String t = reply.trim();
        List<String> candidates = new ArrayList<>();
        Matcher m = FENCE.matcher(t);
        if (m.find()) {
            candidates.add(m.group(1).trim());
        }
        candidates.add(t);
        for (String c : candidates) {
            JsonNode parsed = tryParse(c);
            if (parsed != null && parsed.isContainerNode()) {
                return parsed;
            }
            String balanced = firstBalancedObject(c);
            if (balanced != null) {
                parsed = tryParse(balanced);
                if (parsed != null && parsed.isContainerNode()) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private JsonNode tryParse(String s) {
        if (s.isEmpty()) {
            return null;
        }
        try {
            return mapper.readTree(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstBalancedObject(String s) {
        int start = s.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return s.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    private static List<StepTrace> redactTraces(List<StepTrace> traces, Set<String> secrets) {
        if (secrets.isEmpty()) {
            return List.copyOf(traces);
        }
        List<StepTrace> out = new ArrayList<>(traces.size());
        for (StepTrace t : traces) {
            out.add(new StepTrace(t.stepId(), t.type(), t.status(), t.startedAt(), t.finishedAt(), t.durationMs(),
                    redact(t.input(), secrets), redact(t.output(), secrets),
                    t.error() == null ? null : redactString(t.error(), secrets), t.usage()));
        }
        return List.copyOf(out);
    }

    static JsonNode redact(JsonNode node, Set<String> secrets) {
        if (node == null || secrets.isEmpty()) {
            return node;
        }
        if (node.isTextual()) {
            String r = redactString(node.textValue(), secrets);
            return r.equals(node.textValue()) ? node : TextNode.valueOf(r);
        }
        if (node.isObject()) {
            ObjectNode out = ((ObjectNode) node).objectNode();
            node.fields().forEachRemaining(e -> out.set(redactString(e.getKey(), secrets), redact(e.getValue(), secrets)));
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = ((ArrayNode) node).arrayNode();
            node.forEach(c -> out.add(redact(c, secrets)));
            return out;
        }
        return node;
    }

    static String redactString(String s, Set<String> secrets) {
        if (s == null || secrets.isEmpty()) {
            return s;
        }
        String out = s;
        for (String secret : secrets.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
            out = out.replace(secret, REDACTED);
        }
        return out;
    }
}
