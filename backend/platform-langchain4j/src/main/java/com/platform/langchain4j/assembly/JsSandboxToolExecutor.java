package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.SystemVariables;
import com.platform.domain.Tool;
import com.platform.langchain4j.variables.ToolVariablesPort;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dispatches a {@code JAVASCRIPT}-kind {@link Tool} call in a locked-down GraalVM Polyglot
 * {@link Context} — no host/filesystem/network/process access beyond the {@code input}/
 * {@code state}/{@code vars}/{@code console} globals explicitly injected below.
 *
 * <p><b>Binding convention</b>: {@code implementationBinding} is {@code {"code": "<js source>"}}.
 *
 * <p><b>Calling convention (documented here for the tool-editor UI to prompt against)</b>: the
 * script runs with {@code input}/{@code state}/{@code vars}/{@code console} already bound as
 * top-level globals. After evaluating the script, this executor checks whether a top-level
 * {@code function main(input, state, vars) { ... }} was defined:
 * <ul>
 *   <li>if so, it is called with {@code (input, state, vars)} and its return value is the tool's
 *       result — use this shape when you want an explicit, readable entry point;
 *   <li>otherwise, the script's own completion value (JS's normal "last expression evaluated"
 *       semantics — the same value {@code eval} would return) is the tool's result — use this
 *       shape for a short one-off script that doesn't need a named function.
 * </ul>
 * Either convention may freely reference the {@code input}/{@code state}/{@code vars}/{@code console}
 * globals directly instead of (or in addition to) {@code main}'s parameters — they're the same
 * objects either way.
 *
 * <p><b>Injected globals</b>:
 * <ul>
 *   <li>{@code input} — this call's LLM-provided tool arguments, as a real (parsed, not templated)
 *       JS object/array/value tree;
 *   <li>{@code vars} — this tool's environment's {@code environment_variables}, as a read-only JS
 *       object (secrets already decrypted to real values — see {@link ToolVariablesPort});
 *   <li>{@code state} — an object exposing {@code state.get(key)} (reads the conversation's current
 *       snapshot, reflecting any {@code set} already made earlier in this same execution) and
 *       {@code state.set(key, value)} (stages a write; actual persistence to
 *       {@code conversation_state} happens in {@link ToolVariablesPort#saveConversationState} after
 *       this method returns successfully — never inside the sandbox itself);
 *   <li>{@code system} — the read-only {@code system.*} variables
 *       ({@code com.platform.domain.SystemVariables}), computed fresh for this call and deep-frozen
 *       (writes are ignored, or throw in strict mode);
 *   <li>{@code console} — {@code .log(...)}/{@code .warn(...)}/{@code .error(...)}, each appending
 *       a {@link JsConsoleEntry} to the list this method's {@link ToolTestOutcome} carries back.
 * </ul>
 *
 * <p><b>Sandbox configuration</b>: {@code allowHostAccess} is restricted to only the
 * {@code @HostAccess.Export}-annotated methods on the specific {@link JsConsole}/{@link JsState}
 * instances injected below (plus read-only element/property access into plain Java
 * {@code Map}/{@code List} values state.get() might return — {@code allowMapAccess}/
 * {@code allowListAccess}/{@code allowArrayAccess}, which GraalVM documents as safe to enable
 * independently of arbitrary host-method-call access) — a script cannot reach any other JVM class
 * or method. {@code allowHostClassLookup} unconditionally returns {@code false}, so even
 * {@code Java.type(...)} cannot resolve a class name. {@code allowIO}/{@code allowNativeAccess}/
 * {@code allowCreateThread}/{@code allowCreateProcess}/{@code allowEnvironmentAccess} are all
 * denied. See {@code JsSandboxEscapeTest} for this configuration actually being exercised against
 * real escape attempts, not just assumed correct from the builder calls.
 *
 * <p><b>Timeout</b>: a daemon watchdog thread calls {@link Context#close(boolean)} with
 * {@code true} (force-interrupt) after {@code timeout} elapses — the pattern GraalVM's own
 * embedding documentation describes for cancelling a runaway guest-language call from another
 * thread; {@link Context#close(boolean)} is safe to call again (a no-op) from this method's own
 * try-with-resources cleanup if the watchdog already force-closed it.
 */
class JsSandboxToolExecutor implements TestableToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(JsSandboxToolExecutor.class);

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private final Tool tool;
    private final ObjectMapper objectMapper;
    private final ToolVariablesPort variablesPort;
    private final UUID conversationId;
    private final Duration timeout;

    JsSandboxToolExecutor(Tool tool, ObjectMapper objectMapper, ToolVariablesPort variablesPort, UUID conversationId) {
        this(tool, objectMapper, variablesPort, conversationId, DEFAULT_TIMEOUT);
    }

    JsSandboxToolExecutor(
            Tool tool, ObjectMapper objectMapper, ToolVariablesPort variablesPort, UUID conversationId,
            Duration timeout) {
        this.tool = tool;
        this.objectMapper = objectMapper;
        this.variablesPort = variablesPort;
        this.conversationId = conversationId;
        this.timeout = timeout;
    }

    @Override
    public String execute(ToolExecutionRequest request, Object memoryId) {
        ToolTestOutcome outcome = runForTest(request.arguments());
        if (!outcome.success()) {
            // Don't relay the real error message verbatim: a script's error can echo back
            // whatever input/state/vars it was working with — see ToolExecutionErrors.
            log.warn("JavaScript tool '{}' execution failed: {}", tool.slug(), outcome.errorMessage());
            return "Error: JavaScript tool '" + tool.slug() + "' failed to execute. See server logs for details.";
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
        JsonNode binding = tool.implementationBinding();
        if (binding == null || !binding.hasNonNull("code")) {
            return ToolTestOutcome.failure(
                    "JavaScript tool '" + tool.slug() + "' has no 'code' in implementationBinding", List.of());
        }
        String code = binding.get("code").asText();

        JsonNode input = parseArguments(argumentsJson);
        JsonNode stateSnapshot = variablesPort.loadConversationState(conversationId);
        JsonNode vars = variablesPort.loadEnvironmentVariables(tool.environmentId());
        // Fresh per tool call (the conversation clock is read now, not at turn start).
        JsonNode system = variablesPort.loadSystemVariables(conversationId, tool.environmentId());

        List<JsConsoleEntry> consoleLogs = Collections.synchronizedList(new ArrayList<>());
        Map<String, JsonNode> stateWrites = new ConcurrentHashMap<>();

        HostAccess hostAccess = HostAccess.newBuilder(HostAccess.NONE)
                .allowAccessAnnotatedBy(HostAccess.Export.class)
                .allowArrayAccess(true)
                .allowListAccess(true)
                .allowMapAccess(true)
                .build();

        try (Context context = Context.newBuilder("js")
                .allowAllAccess(false)
                .allowHostAccess(hostAccess)
                .allowIO(IOAccess.NONE)
                .allowNativeAccess(false)
                .allowCreateThread(false)
                .allowCreateProcess(false)
                .allowEnvironmentAccess(EnvironmentAccess.NONE)
                .allowHostClassLookup(className -> false)
                .build()) {

            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(timeout.toMillis());
                    context.close(true);
                } catch (InterruptedException expectedWhenExecutionFinishesInTime) {
                    // The eval finished (or the request is being torn down) before the timeout — the
                    // finally block below interrupts this thread; nothing left to do.
                } catch (Exception forceCloseFailure) {
                    log.warn("Failed to force-close timed-out JS sandbox for tool '{}'", tool.slug(), forceCloseFailure);
                }
            }, "js-sandbox-watchdog-" + tool.slug());
            watchdog.setDaemon(true);
            watchdog.start();

            try {
                Value bindings = context.getBindings("js");
                bindings.putMember("input", jsonToJs(context, input));
                bindings.putMember("vars", jsonToJs(context, vars));
                bindings.putMember("console", new JsConsole(consoleLogs, objectMapper));
                bindings.putMember("state", new JsState(stateSnapshot, stateWrites, objectMapper));
                installFrozenSystem(context, system);

                Value evalResult = context.eval("js", code);
                Value mainFn = bindings.getMember("main");
                Value result = mainFn != null && mainFn.canExecute()
                        ? mainFn.execute(bindings.getMember("input"), bindings.getMember("state"), bindings.getMember("vars"))
                        : evalResult;

                JsonNode outputNode = valueToJson(result, objectMapper);
                if (conversationId != null && !stateWrites.isEmpty()) {
                    variablesPort.saveConversationState(conversationId, stateWrites);
                }
                Object output = outputNode == null || outputNode.isNull()
                        ? null
                        : objectMapper.treeToValue(outputNode, Object.class);
                return ToolTestOutcome.success(output, List.copyOf(consoleLogs));
            } catch (PolyglotException e) {
                String message = e.isCancelled()
                        ? "Script exceeded the " + timeout.toMillis() + "ms execution time limit"
                        : e.getMessage();
                return ToolTestOutcome.failure(message, List.copyOf(consoleLogs));
            } finally {
                watchdog.interrupt();
            }
        } catch (Exception e) {
            log.warn("JavaScript tool '{}' sandbox failed: {}", tool.slug(), e.toString(), e);
            return ToolTestOutcome.failure(e.getClass().getSimpleName() + ": " + e.getMessage(), List.copyOf(consoleLogs));
        }
    }

    /**
     * Defines the read-only {@code system} global: a deep-frozen plain object bound as a
     * non-writable, non-configurable property of {@code globalThis}. Assigning to it or to any of its
     * fields is silently ignored in sloppy mode and throws a {@code TypeError} in strict mode;
     * {@code delete system} fails the same way. Never persisted anywhere.
     */
    static void installFrozenSystem(Context context, JsonNode system) {
        String json = system == null || !system.isObject() ? "{}" : system.toString();
        context.eval("js", """
                (function (json) {
                  const deepFreeze = (o) => {
                    if (o && typeof o === 'object' && !Object.isFrozen(o)) {
                      Object.values(o).forEach(deepFreeze);
                      Object.freeze(o);
                    }
                    return o;
                  };
                  Object.defineProperty(globalThis, 'system', {
                    value: deepFreeze(JSON.parse(json)),
                    writable: false,
                    configurable: false,
                    enumerable: true
                  });
                })
                """).execute(json);
    }

    private JsonNode parseArguments(String arguments) {
        try {
            return objectMapper.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    /** Parses {@code node} as real JS data via the sandboxed context's own {@code JSON.parse} — no
     * host object exposure needed at all for plain read-only data like {@code input}/{@code vars}. */
    private static Value jsonToJs(Context context, JsonNode node) {
        String json = node == null ? "null" : node.toString();
        return context.eval("js", "JSON.parse").execute(json);
    }

    /** Converts a GraalVM {@link Value} (a script's return value, or a {@code state.set} argument)
     * into a Jackson {@link JsonNode}, recursively. */
    static JsonNode valueToJson(Value value, ObjectMapper objectMapper) {
        if (value == null || value.isNull()) {
            return JsonNodeFactory.instance.nullNode();
        }
        if (value.isBoolean()) {
            return JsonNodeFactory.instance.booleanNode(value.asBoolean());
        }
        if (value.isNumber()) {
            return value.fitsInLong()
                    ? JsonNodeFactory.instance.numberNode(value.asLong())
                    : JsonNodeFactory.instance.numberNode(value.asDouble());
        }
        if (value.isString()) {
            return JsonNodeFactory.instance.textNode(value.asString());
        }
        if (value.hasArrayElements()) {
            ArrayNode array = objectMapper.createArrayNode();
            long size = value.getArraySize();
            for (long i = 0; i < size; i++) {
                array.add(valueToJson(value.getArrayElement(i), objectMapper));
            }
            return array;
        }
        if (value.hasMembers()) {
            ObjectNode object = objectMapper.createObjectNode();
            for (String key : value.getMemberKeys()) {
                object.set(key, valueToJson(value.getMember(key), objectMapper));
            }
            return object;
        }
        // undefined, a function, or some other non-data value with no useful JSON shape.
        return JsonNodeFactory.instance.nullNode();
    }

    /** {@code console.log}/{@code .warn}/{@code .error} — the only host object exposed purely to
     * capture output, no reflective capability beyond the three exported methods below. */
    public static final class JsConsole {
        private final List<JsConsoleEntry> entries;
        private final ObjectMapper objectMapper;

        JsConsole(List<JsConsoleEntry> entries, ObjectMapper objectMapper) {
            this.entries = entries;
            this.objectMapper = objectMapper;
        }

        @HostAccess.Export
        public void log(Value... args) {
            entries.add(new JsConsoleEntry("log", formatArgs(args), System.currentTimeMillis()));
        }

        @HostAccess.Export
        public void warn(Value... args) {
            entries.add(new JsConsoleEntry("warn", formatArgs(args), System.currentTimeMillis()));
        }

        @HostAccess.Export
        public void error(Value... args) {
            entries.add(new JsConsoleEntry("error", formatArgs(args), System.currentTimeMillis()));
        }

        private String formatArgs(Value[] args) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < args.length; i++) {
                if (i > 0) {
                    sb.append(' ');
                }
                Value arg = args[i];
                sb.append(arg.isString() ? arg.asString() : valueToJson(arg, objectMapper).toString());
            }
            return sb.toString();
        }
    }

    /** {@code state.get(key)}/{@code state.set(key, value)} — reads/writes a local, in-memory view
     * seeded from {@link ToolVariablesPort#loadConversationState}; actual persistence back to
     * {@code conversation_state} happens after this executor's call returns successfully (see class
     * javadoc), never inside the sandbox. */
    public static final class JsState {
        private final Map<String, Object> current = new ConcurrentHashMap<>();
        private final Map<String, JsonNode> writes;
        private final ObjectMapper objectMapper;

        JsState(JsonNode snapshot, Map<String, JsonNode> writes, ObjectMapper objectMapper) {
            this.writes = writes;
            this.objectMapper = objectMapper;
            if (snapshot != null) {
                snapshot.fields().forEachRemaining(entry ->
                        current.put(entry.getKey(), objectMapper.convertValue(entry.getValue(), Object.class)));
            }
        }

        @HostAccess.Export
        public Object get(String key) {
            return current.get(key);
        }

        @HostAccess.Export
        public void set(String key, Value value) {
            if (SystemVariables.isReservedStateKey(key)) {
                // The replay clock pin is only settable when a conversation is created.
                throw new IllegalArgumentException("state key '" + key + "' is reserved");
            }
            JsonNode node = valueToJson(value, objectMapper);
            writes.put(key, node);
            current.put(key, objectMapper.convertValue(node, Object.class));
        }
    }
}
