package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.platform.domain.Tool;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Dispatches an {@code HTTP}-kind {@link Tool} call via {@code java.net.http.HttpClient}.
 *
 * <p><b>Binding convention</b>: {@code implementationBinding} carries:
 * <ul>
 *   <li>{@code url} (required, string) — {@code {{...}}}-templated, see below;
 *   <li>{@code method} (optional, default {@code GET}) — one of {@code GET}/{@code POST}/
 *       {@code PUT}/{@code PATCH}/{@code DELETE};
 *   <li>{@code headers} (optional, object of header-name → templated string value);
 *   <li>{@code bodyType} (optional, one of {@code JSON} (default) / {@code FORM_URLENCODED} /
 *       {@code RAW} / {@code NONE} — matches frontend-next's {@code HttpBodyType} exactly, see
 *       {@code src/types/platform.ts}) — how {@code body} is encoded onto the wire; only consulted
 *       for {@code POST}/{@code PUT}/{@code PATCH}. {@code JSON}: {@code body} is a JSON template
 *       whose string leaves are {@code {{...}}}-resolved via {@link VariableResolver#renderJson}
 *       and sent as a JSON object; when {@code body} is absent, the tool call's raw LLM arguments
 *       are sent verbatim as the JSON body (unchanged pre-body-type behavior). {@code
 *       FORM_URLENCODED}: {@code body} (an object template, each value {@code {{...}}}-resolved as
 *       a string) — or, when absent, the raw LLM arguments — is encoded as {@code
 *       application/x-www-form-urlencoded} {@code key=value&...} pairs. {@code RAW}: {@code body}
 *       is a single string template ({@code {{...}}}-resolved as plain text, not JSON) sent
 *       verbatim as the request body — the right shape for an XML (or any other non-JSON/non-form)
 *       payload, paired with an explicit {@code Content-Type} header (defaults to {@code
 *       bodyContentType} when set, else {@code text/plain}, unless the {@code headers} binding sets
 *       its own). {@code NONE}: no body is sent at all, even for a body-carrying method.
 *   <li>{@code body} (optional; shape depends on {@code bodyType} above, ignored when {@code NONE}).
 *   <li>{@code bodyContentType} (optional, {@code RAW} only) — default {@code Content-Type} when
 *       {@code headers} doesn't set one explicitly.
 *   <li>{@code responseMapping} (optional, array of {@code {responsePath, stateKey, fallback?}}) —
 *       after a successful call, extract values out of the (JSON) response body straight into
 *       conversation state, without a {@code JAVASCRIPT} tool's explicit {@code state.set(...)}.
 *       Each {@code responsePath} is a bare, null-safe {@code a.b[0].c}-style path (no {@code {{}}}
 *       wrapper, no namespace prefix — this isn't {@link VariableResolver} territory, it's
 *       extraction, not templating) resolved against the parsed response body; a missing path, a
 *       non-JSON response body, or indexing past an array's end all resolve to "no value" rather
 *       than throwing. When a mapping's value is missing, its optional {@code fallback} literal is
 *       written instead; with no {@code fallback} either, that mapping is skipped entirely (no
 *       write, no error) — the null-safety the feature exists for. Resolved (or fallback) values
 *       are written via {@link ToolVariablesPort#saveConversationState}, the exact same call a
 *       {@code JAVASCRIPT} tool's {@code state.set(...)} already makes — so a mapped write gets the
 *       same real {@code STATE_UPDATE} trace row + OTel span event that path already produces
 *       (see {@code ToolVariablesPortImpl.saveConversationState}'s javadoc), with no separate
 *       tracing logic needed here. Applies identically whether the call came from a live
 *       conversation ({@link #execute}) or a Tool Editor test run ({@link #runForTest} — the
 *       Run panel/modal calls this directly), since both funnel through {@link #runForTest}; with
 *       no {@code conversationId} (a standalone test run), the write is a documented no-op (see
 *       that port method's own null-guard) rather than an error.
 * </ul>
 *
 * <p><b>Variable substitution</b>: {@code url}, every header value, and (when present) {@code body}
 * are resolved against the three sources {@link ToolVariablesPort} + the current call's arguments
 * expose — {@code {{input.foo}}} (this call's LLM-provided arguments), {@code {{state.foo}}}
 * (conversation-scoped mutable state), {@code {{vars.foo}}} (environment-scoped common variables)
 * — via {@link VariableResolver}, shared with {@code JsSandboxToolExecutor}'s variable *loading*
 * (not templating — see that class's javadoc for why it doesn't need {@link VariableResolver}
 * itself).
 *
 * <p><b>Argument-to-request mapping</b> (unchanged from before variables existed, now applied to
 * the already-templated {@code url}): for {@code GET}/{@code DELETE}, each top-level argument
 * that the {@code url}/{@code headers} templates did <i>not</i> already reference via
 * {@code {{input.<name>...}}} becomes a URL-encoded query parameter (in addition to anything the
 * templated {@code url} itself already contains) — an argument consumed by e.g.
 * {@code /orders/{{input.orderId}}} is not repeated as {@code ?orderId=...}; for {@code POST}/{@code PUT}/{@code PATCH}, the body (templated, or the raw
 * arguments if no {@code body} template was given) is sent as the request body. {@code
 * Content-Type: application/json} is set by default for a body-carrying request unless the
 * {@code headers} binding explicitly sets its own {@code Content-Type} (case-insensitive).
 *
 * <p>The response body is parsed as JSON when possible (for a well-shaped
 * {@link TestableToolExecutor#runForTest} result), else returned as a raw string either way; a
 * request failure is caught and turned into an error result rather than propagated, so a single
 * failing tool call doesn't kill the whole conversation.
 */
class HttpToolExecutor implements TestableToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(HttpToolExecutor.class);

    private static final Set<String> SUPPORTED_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH");
    // Wire values match frontend-next's `HttpBodyType` (`src/types/platform.ts`) exactly — this is
    // the one contract both sides were designed against, so don't rename either side independently.
    private static final Set<String> BODY_TYPES = Set.of("JSON", "FORM_URLENCODED", "RAW", "NONE");

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final Tool tool;
    private final ObjectMapper objectMapper;
    private final ToolVariablesPort variablesPort;
    private final UUID conversationId;

    HttpToolExecutor(Tool tool, ObjectMapper objectMapper, ToolVariablesPort variablesPort, UUID conversationId) {
        this.tool = tool;
        this.objectMapper = objectMapper;
        this.variablesPort = variablesPort;
        this.conversationId = conversationId;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        ToolTestOutcome outcome = runForTest(request.arguments());
        if (!outcome.success()) {
            // Don't relay the real error message verbatim: for a failed outbound HTTP call it can
            // carry internal hostnames/ports or other request-shape detail — see ToolExecutionErrors.
            log.warn("HTTP tool '{}' execution failed: {}", tool.slug(), outcome.errorMessage());
            return "Error: HTTP tool '" + tool.slug() + "' failed to execute. See server logs for details.";
        }
        Object output = outcome.output();
        if (output == null) {
            return "";
        }
        if (output instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(output);
        } catch (Exception e) {
            return String.valueOf(output);
        }
    }

    @Override
    public ToolTestOutcome runForTest(String argumentsJson) {
        try {
            JsonNode binding = tool.implementationBinding();
            if (binding == null || !binding.hasNonNull("url")) {
                return ToolTestOutcome.failure(
                        "HTTP tool '" + tool.slug() + "' has no 'url' in implementationBinding", List.of());
            }

            JsonNode input = parseArguments(argumentsJson);
            JsonNode state = variablesPort.loadConversationState(conversationId);
            JsonNode vars = variablesPort.loadEnvironmentVariables(tool.environmentId());
            // Fresh per tool call: {{system.vf_now}} etc. reflect this call's clock reading.
            JsonNode system = variablesPort.loadSystemVariables(conversationId, tool.environmentId());

            String method = binding.hasNonNull("method")
                    ? binding.get("method").asText().toUpperCase(Locale.ROOT)
                    : "GET";
            if (!SUPPORTED_METHODS.contains(method)) {
                return ToolTestOutcome.failure(
                        "Unsupported HTTP method '" + method + "' for tool '" + tool.slug() + "'", List.of());
            }

            String urlTemplate = binding.get("url").asText();
            String url = VariableResolver.render(urlTemplate, input, state, vars, system);
            boolean hasBody = BODY_METHODS.contains(method);

            String bodyType = binding.hasNonNull("bodyType")
                    ? binding.get("bodyType").asText().toUpperCase(Locale.ROOT)
                    : "JSON";
            if (!BODY_TYPES.contains(bodyType)) {
                bodyType = "JSON";
            }

            boolean sendsBody = hasBody && !"NONE".equals(bodyType);

            HttpRequest.Builder requestBuilder;
            if (sendsBody) {
                JsonNode bodyTemplate = binding.get("body");
                String bodyString = switch (bodyType) {
                    case "FORM_URLENCODED" -> encodeForm(
                            bodyTemplate != null && !bodyTemplate.isNull() ? bodyTemplate : input, input, state, vars, system);
                    case "RAW" -> bodyTemplate != null && !bodyTemplate.isNull()
                            ? VariableResolver.render(bodyTemplate.asText(), input, state, vars, system)
                            : input.toString();
                    default -> bodyTemplate != null && !bodyTemplate.isNull()
                            ? jsonBody(VariableResolver.renderJson(bodyTemplate, input, state, vars, system)).toString()
                            : input.toString();
                };
                requestBuilder = HttpRequest.newBuilder(URI.create(url))
                        .method(method, HttpRequest.BodyPublishers.ofString(bodyString));
            } else if (hasBody) {
                // BODY_METHODS (POST/PUT/PATCH) with bodyType NONE — send with no body at all rather
                // than falling back to raw-argument JSON.
                requestBuilder = HttpRequest.newBuilder(URI.create(url)).method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                // Only arguments the url/header templates did NOT already consume become query
                // parameters — `/orders/{{input.orderId}}` must not also send `?orderId=...`.
                // Unreferenced arguments keep the original append behavior.
                Set<String> consumed = templateConsumedInputKeys(urlTemplate, binding.get("headers"));
                String queryUrl = appendQueryParams(url, input, consumed);
                requestBuilder = "DELETE".equals(method)
                        ? HttpRequest.newBuilder(URI.create(queryUrl)).method("DELETE", HttpRequest.BodyPublishers.noBody())
                        : HttpRequest.newBuilder(URI.create(queryUrl)).GET();
            }

            boolean explicitContentType = false;
            JsonNode headers = binding.get("headers");
            if (headers != null && headers.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> fields = headers.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    String headerValue = VariableResolver.render(entry.getValue().asText(), input, state, vars, system);
                    requestBuilder.header(entry.getKey(), headerValue);
                    if ("content-type".equalsIgnoreCase(entry.getKey())) {
                        explicitContentType = true;
                    }
                }
            }
            if (sendsBody && !explicitContentType) {
                String defaultContentType = switch (bodyType) {
                    case "FORM_URLENCODED" -> "application/x-www-form-urlencoded";
                    case "RAW" -> binding.hasNonNull("bodyContentType")
                            ? binding.get("bodyContentType").asText()
                            : "text/plain";
                    default -> "application/json";
                };
                requestBuilder.header("Content-Type", defaultContentType);
            }

            HttpResponse<String> response =
                    HTTP_CLIENT.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
            applyResponseMappings(binding, response.body());
            return ToolTestOutcome.success(parseResponseBody(response.body()), List.of());
        } catch (Exception e) {
            log.warn("HTTP tool '{}' execution failed: {}", tool.slug(), e.toString(), e);
            return ToolTestOutcome.failure(e.getClass().getSimpleName() + ": " + e.getMessage(), List.of());
        }
    }

    /**
     * Extracts {@code responseMapping} entries out of {@code response} into conversation state —
     * see this class's javadoc for the full contract. Never throws: a non-JSON response body, an
     * empty/absent {@code responseMapping}, or a malformed mapping entry all degrade to "nothing to
     * write" rather than failing the call that already succeeded on the wire.
     */
    private void applyResponseMappings(JsonNode binding, String responseBody) {
        JsonNode mappings = binding.get("responseMapping");
        if (mappings == null || !mappings.isArray() || mappings.isEmpty()) {
            return;
        }
        JsonNode responseJson;
        try {
            responseJson = objectMapper.readTree(responseBody == null || responseBody.isBlank() ? "{}" : responseBody);
        } catch (Exception e) {
            log.debug("Tool '{}' response is not JSON — skipping {} response mapping(s).", tool.slug(), mappings.size());
            return;
        }
        Map<String, JsonNode> writes = new LinkedHashMap<>();
        for (JsonNode mapping : mappings) {
            String responsePath = textOrNull(mapping.get("responsePath"));
            String stateKey = textOrNull(mapping.get("stateKey"));
            if (responsePath == null || responsePath.isBlank() || stateKey == null || stateKey.isBlank()) {
                continue;
            }
            JsonNode resolved = resolveResponsePath(responseJson, responsePath);
            JsonNode fallback = mapping.get("fallback");
            boolean resolvedIsMissing = resolved == null || resolved.isMissingNode() || resolved.isNull();
            JsonNode value = resolvedIsMissing ? (fallback != null && !fallback.isNull() ? fallback : null) : resolved;
            if (value != null) {
                writes.put(stateKey, value);
            }
        }
        if (!writes.isEmpty()) {
            variablesPort.saveConversationState(conversationId, writes);
        }
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    /**
     * Null-safe {@code a.b[0].c}-style path resolution against an arbitrary JSON value — deliberately
     * NOT {@link VariableResolver}: there's no {@code {{}}} wrapper, no {@code input}/{@code state}/
     * {@code vars} namespace, and no section/filter grammar to support here, just plain extraction
     * out of a response body. Missing/out-of-bounds/non-container at any hop resolves to
     * {@link MissingNode} rather than throwing, mirroring {@link VariableResolver}'s own
     * null-safety discipline.
     */
    private static JsonNode resolveResponsePath(JsonNode root, String path) {
        JsonNode current = root == null ? MissingNode.getInstance() : root;
        for (String rawSegment : path.split("\\.")) {
            if (rawSegment.isBlank()) {
                continue;
            }
            String name = rawSegment;
            Integer index = null;
            int bracket = rawSegment.indexOf('[');
            if (bracket >= 0 && rawSegment.endsWith("]")) {
                name = rawSegment.substring(0, bracket);
                try {
                    index = Integer.parseInt(rawSegment.substring(bracket + 1, rawSegment.length() - 1));
                } catch (NumberFormatException ignored) {
                    // Malformed index (e.g. "items[]" or "items[x]") — treat as no index at all
                    // rather than failing the whole path resolution.
                }
            }
            if (!name.isEmpty()) {
                current = current.path(name);
            }
            if (index != null) {
                current = current.path(index);
            }
        }
        return current;
    }

    private JsonNode parseArguments(String arguments) {
        try {
            return objectMapper.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    /**
     * A JSON body template stored as text (the editor saves {@code "{\"id\": \"{{input.id}}\"}"}, a
     * JSON <em>string</em>) used to go out as a quoted string literal. When the rendered text is
     * itself a JSON object or array, send that structure instead. Anything else (a plain string, a
     * number-looking text, invalid JSON) keeps the previous behaviour: the value as rendered.
     */
    JsonNode jsonBody(JsonNode rendered) {
        if (rendered == null || !rendered.isTextual()) {
            return rendered;
        }
        String text = rendered.asText().trim();
        if (!(text.startsWith("{") && text.endsWith("}")) && !(text.startsWith("[") && text.endsWith("]"))) {
            return rendered;
        }
        try {
            JsonNode parsed = objectMapper.readTree(text);
            return parsed != null && (parsed.isObject() || parsed.isArray()) ? parsed : rendered;
        } catch (Exception notJson) {
            return rendered;
        }
    }

    private Object parseResponseBody(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        try {
            return objectMapper.readValue(body, Object.class);
        } catch (Exception e) {
            return body;
        }
    }

    /**
     * Encodes {@code source} (expected to be a JSON object — either the {@code body} template or,
     * when none was given, the raw LLM arguments) as {@code application/x-www-form-urlencoded}
     * {@code key=value&...} pairs. Each value is first {@code {{...}}}-resolved as a plain string
     * (never as JSON — a form field has no native type system) via {@link VariableResolver#render},
     * then percent-encoded. A non-object {@code source} (or one with no fields) encodes to an empty
     * string, mirroring {@link #appendQueryParams}'s own empty-arguments behavior.
     */
    private static String encodeForm(JsonNode source, JsonNode input, JsonNode state, JsonNode vars, JsonNode system) {
        if (source == null || !source.isObject() || !source.fieldNames().hasNext()) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        Iterator<Map.Entry<String, JsonNode>> fields = source.fields();
        boolean first = true;
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String rawValue = entry.getValue().isTextual()
                    ? VariableResolver.render(entry.getValue().asText(), input, state, vars, system)
                    : entry.getValue().asText();
            if (!first) {
                result.append("&");
            }
            result.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append("=")
                    .append(URLEncoder.encode(rawValue, StandardCharsets.UTF_8));
            first = false;
        }
        return result.toString();
    }

    /** Top-level {@code input} keys referenced by the url template or any header value template. */
    static Set<String> templateConsumedInputKeys(String urlTemplate, JsonNode headers) {
        Set<String> consumed = new HashSet<>(VariableResolver.referencedInputKeys(urlTemplate));
        if (headers != null && headers.isObject()) {
            headers.elements().forEachRemaining(value -> {
                if (value.isTextual()) {
                    consumed.addAll(VariableResolver.referencedInputKeys(value.asText()));
                }
            });
        }
        return consumed;
    }

    /**
     * Appends every top-level argument NOT in {@code excludedKeys} as a URL-encoded query
     * parameter. Returns {@code baseUrl} unchanged when
     * nothing is left to append.
     */
    static String appendQueryParams(String baseUrl, JsonNode arguments, Set<String> excludedKeys) {
        if (arguments == null || !arguments.isObject()) {
            return baseUrl;
        }
        StringBuilder result = new StringBuilder(baseUrl);
        Iterator<Map.Entry<String, JsonNode>> fields = arguments.fields();
        boolean first = true;
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (excludedKeys.contains(entry.getKey())) {
                continue;
            }
            if (first) {
                result.append(baseUrl.contains("?") ? "&" : "?");
            } else {
                result.append("&");
            }
            result.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append("=")
                    .append(URLEncoder.encode(entry.getValue().asText(), StandardCharsets.UTF_8));
            first = false;
        }
        return result.toString();
    }
}
