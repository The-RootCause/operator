package com.platform.langchain4j.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.Agent;
import com.platform.domain.SubagentEdge;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.SubagentDelegationRequest;
import com.platform.langchain4j.observability.TraceRecorderPort;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Exposes an allowed child {@link Agent} to its parent as an ordinary tool call
 * ({@code delegate_to_<child-slug>}, a single string {@code task} parameter). Enforces
 * {@link SubagentEdge#canDelegate()} and delegation depth/cycle limits at call time (defense in
 * depth — a caller shouldn't even offer this tool to the model when the edge doesn't allow it, but
 * this checks again since a grant/edge can change mid-conversation), and redacts the child's output
 * per {@link SubagentEdge#canReadOutput()}. Also surfaces {@link SubagentEdge#entryCondition()} (in
 * {@link #specification()}'s tool description, for the parent deciding whether to delegate) and
 * {@link SubagentEdge#exitCondition()} (folded into the task text in {@link #execute}, for the
 * child deciding when its delegated task is done) — see each method's own comment for why those are
 * the chosen integration points given this class's single-shot, synchronous delegation model.
 */
public class DelegatingSubagentTool {

    private static final Logger log = LoggerFactory.getLogger(DelegatingSubagentTool.class);

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Duration DELEGATION_TIMEOUT = Duration.ofMinutes(2);

    private final Agent childAgent;
    private final SubagentEdge edge;
    private final ExecutionContext executionContext;
    private final Function<SubagentDelegationRequest, Assistant> subagentDelegate;
    // Resolves {{state.*}}/{{vars.*}} (entryCondition, specification()) and {{state.*}}/{{vars.*}}/
    // {{input.task}} (exitCondition, execute()) against the PARENT's own conversation/environment —
    // this tool call happens inside the parent's turn, so entryCondition/exitCondition are authored
    // from the parent's point of view. May be null (e.g. a standalone test-run assembly with no
    // conversation/environment to resolve against), in which case both conditions simply render any
    // {{...}} syntax they contain as empty/missing rather than throwing.
    private final ToolVariablesPort toolVariablesPort;
    private final UUID conversationId;
    private final UUID environmentId;
    // Records the child's OWN tool/delegation calls as real agent_execution_traces rows — see this
    // field's use in runToCompletion() and TraceRecorderPort's javadoc for the gap this closes. May
    // be null (e.g. a standalone test-run assembly with no conversation to attribute a trace to),
    // in which case child tool calls simply aren't recorded, same as today.
    private final TraceRecorderPort traceRecorderPort;

    public DelegatingSubagentTool(
            Agent childAgent,
            SubagentEdge edge,
            ExecutionContext executionContext,
            Function<SubagentDelegationRequest, Assistant> subagentDelegate,
            ToolVariablesPort toolVariablesPort,
            UUID conversationId,
            UUID environmentId,
            TraceRecorderPort traceRecorderPort) {
        this.childAgent = childAgent;
        this.edge = edge;
        this.executionContext = executionContext;
        this.subagentDelegate = subagentDelegate;
        this.toolVariablesPort = toolVariablesPort;
        this.conversationId = conversationId;
        this.environmentId = environmentId;
        this.traceRecorderPort = traceRecorderPort;
    }

    public String toolName() {
        return "delegate_to_" + childAgent.slug();
    }

    public ToolSpecification specification() {
        StringBuilder description = new StringBuilder("Delegate a task to the '" + childAgent.name() + "' subagent.");
        if (childAgent.description() != null && !childAgent.description().isBlank()) {
            description.append(' ').append(childAgent.description());
        }
        // entryCondition is the parent-facing half of the edge's two natural-language delegation
        // signals — it's the model deciding whether to call this tool at all, so it belongs in the
        // tool description it reads before making that call. (exitCondition is the child-facing
        // half — see execute(), where it's folded into the task text the child itself receives.)
        // Resolved once here (turn-start state/vars, same as agent instructions/tool trigger
        // guidance) — state/vars only, no `input` (no "this call's arguments" concept yet).
        if (edge.entryCondition() != null && !edge.entryCondition().isBlank()) {
            String resolvedEntryCondition = VariableResolver.render(edge.entryCondition(), null, loadState(), loadVars(), loadSystem());
            description.append(" Delegate to this subagent when: ").append(resolvedEntryCondition);
        }
        return ToolSpecification.builder()
                .name(toolName())
                .description(description.toString())
                .parameters(JsonObjectSchema.builder()
                        .addStringProperty("task", "The task or question to delegate to this subagent")
                        .required("task")
                        .build())
                .build();
    }

    public ToolExecutor executor() {
        return this::execute;
    }

    private String execute(ToolExecutionRequest request, Object memoryId) {
        if (!edge.canDelegate()) {
            return "Error: delegation to '" + childAgent.slug() + "' is not permitted (canDelegate=false).";
        }

        String task;
        try {
            JsonNode arguments = OBJECT_MAPPER.readTree(
                    request.arguments() == null || request.arguments().isBlank() ? "{}" : request.arguments());
            task = arguments.hasNonNull("task") ? arguments.get("task").asText() : "";
        } catch (Exception e) {
            return "Error: could not parse delegation arguments for '" + childAgent.slug() + "': " + e.getMessage();
        }

        // The child's "caller" bucket is keyed "task" and carries the RAW task text — parsed above,
        // before exitCondition (our own injected instruction, not the caller's content) is appended
        // below — so a source:"caller" param binding on a tool this child calls sees exactly what
        // the parent asked for, not our own bookkeeping text tacked onto it.
        ExecutionContext childContext;
        try {
            childContext = executionContext.withChild(childAgent.id(), childCallerInputs(task));
        } catch (IllegalStateException e) {
            return "Error: cannot delegate to '" + childAgent.slug() + "': " + e.getMessage();
        }
        // exitCondition is the child-facing half of the edge's two delegation signals (see
        // specification()'s entryCondition handling for the parent-facing half). DelegatingSubagentTool
        // runs the child to completion as a single synchronous exchange (runToCompletion below) rather
        // than a real multi-turn back-and-forth, so there's no separate per-edge system-message
        // injection point in the child's assembly (AgentAssemblerImpl.systemMessageProvider is fixed to
        // the child agent's own instructionsText, set once at assembly time, agnostic of which edge
        // triggered it) — folding this into the task text itself is the most direct way to actually get
        // it in front of the child's model for this call.
        if (edge.exitCondition() != null && !edge.exitCondition().isBlank()) {
            // Genuinely per-call (unlike entryCondition, resolved once at specification()-build
            // time): fetched fresh here since execute() can run after earlier tool calls in the
            // same parent turn have already mutated state. The parent's already-parsed raw task
            // text is a legitimate input-shaped value at this specific call site — exposed as
            // {{input.task}} here only (entryCondition never gets an `input` namespace).
            JsonNode taskInput = OBJECT_MAPPER.createObjectNode().set("task", TextNode.valueOf(task));
            String resolvedExitCondition = VariableResolver.render(edge.exitCondition(), taskInput, loadState(), loadVars(), loadSystem());
            task = task + "\n\nYour task is complete when: " + resolvedExitCondition;
        }

        Assistant childAssistant;
        try {
            childAssistant = subagentDelegate.apply(new SubagentDelegationRequest(childAgent.id(), childContext));
        } catch (Exception e) {
            // Don't relay the real exception (message/class/stack trace) to the parent LLM: assembling
            // a child agent can surface internal detail (persistence errors, config/binding issues) —
            // see ToolExecutionErrors in assembly/, whose sanitize-and-log-server-side pattern this
            // mirrors (that class is package-private to assembly/, so it isn't reused directly here).
            log.warn("Failed to assemble subagent '{}' ({}) for delegation: {}", childAgent.slug(), childAgent.id(), e.toString(), e);
            return sanitizedDelegationFailure();
        }

        String childResponse;
        try {
            childResponse = runToCompletion(childAssistant, task);
        } catch (Exception e) {
            log.warn("Delegated subagent '{}' ({}) execution failed: {}", childAgent.slug(), childAgent.id(), e.toString(), e);
            return sanitizedDelegationFailure();
        }

        return edge.canReadOutput() ? childResponse : "[delegation completed, output not visible to this agent]";
    }

    /**
     * The child's caller bucket: {@code task} (the raw task text) plus, when known,
     * {@code customerMessage} — the customer's raw message from this turn, so a child (e.g. an
     * escalation agent) sees the original language and not only the parent's task (its reply checks'
     * {@code languageMatch} reads it; docs/reply-guardrails.md).
     */
    private Map<String, JsonNode> childCallerInputs(String task) {
        String customerMessage = executionContext == null ? null : executionContext.customerMessage();
        if (customerMessage == null) {
            return Map.of("task", TextNode.valueOf(task));
        }
        return Map.of("task", TextNode.valueOf(task),
                ExecutionContext.CUSTOMER_MESSAGE_KEY, TextNode.valueOf(customerMessage));
    }

    private JsonNode loadState() {
        return toolVariablesPort == null ? null : toolVariablesPort.loadConversationState(conversationId);
    }

    private JsonNode loadVars() {
        return toolVariablesPort == null ? null : toolVariablesPort.loadEnvironmentVariables(environmentId);
    }

    /** Fresh {@code system.*} values (conversation clock read now). */
    private JsonNode loadSystem() {
        return toolVariablesPort == null ? null : toolVariablesPort.loadSystemVariables(conversationId, environmentId);
    }

    /**
     * The tool-call result returned to the parent LLM when the delegated child-agent call fails —
     * deliberately generic. The child's name/slug is not sensitive (the parent already knows which
     * subagent it delegated to), but the real exception's message/class/stack trace is never included
     * here: it can carry internal detail (SQL errors, internal class names, file paths, hostnames)
     * that must not flow into the parent's chat/tool-call-result content. The real exception is always
     * logged server-side first, at the call site, via the module's standard SLF4J convention.
     */
    private String sanitizedDelegationFailure() {
        return "Error: delegation to subagent '" + childAgent.slug() + "' failed. See server logs for details.";
    }

    /**
     * A delegated subagent's response is consumed as a single tool-result string by the parent's
     * own tool-calling loop, not streamed further to the end user — so the child's
     * {@code TokenStream} is drained synchronously here into a plain string.
     *
     * <p>Also wires {@code beforeToolExecution}/{@code onToolExecuted} on the child's own
     * {@code TokenStream} — mirroring {@code ChatExecutionService.streamTurn}'s identical wiring for
     * the top-level turn — so the child's OWN tool calls (including a further-nested delegation,
     * recursively, via this same class) get recorded via {@link #traceRecorderPort} instead of
     * vanishing. See {@link TraceRecorderPort}'s javadoc for the gap this closes.
     */
    private String runToCompletion(Assistant assistant, String task) {
        CompletableFuture<String> future = new CompletableFuture<>();
        StringBuilder responseText = new StringBuilder();
        Map<ToolExecutionRequest, Instant> pendingStarts = new ConcurrentHashMap<>();
        assistant.chat(task)
                .onPartialResponse(responseText::append)
                .beforeToolExecution(before -> pendingStarts.put(before.request(), Instant.now()))
                .onToolExecuted(toolExecution -> recordChildToolCall(toolExecution, pendingStarts))
                .onCompleteResponse(response -> future.complete(responseText.toString()))
                .onError(future::completeExceptionally)
                .start();
        try {
            return future.get(DELEGATION_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new RuntimeException("Subagent execution failed or timed out", e);
        }
    }

    /**
     * Records one of the CHILD agent's own tool calls (attributed to {@code childAgent}, not the
     * parent) as a real trace row, via {@link #traceRecorderPort}. {@code parentTraceId} is
     * {@link ExecutionContext#rootTraceId()} — the conversation's top-level turn's own trace, not
     * this specific delegation call's — a deliberate flattening documented on that field's javadoc.
     */
    private void recordChildToolCall(ToolExecution toolExecution, Map<ToolExecutionRequest, Instant> pendingStarts) {
        if (traceRecorderPort == null || conversationId == null) {
            return;
        }
        ToolExecutionRequest request = toolExecution.request();
        Instant startedAt = pendingStarts.remove(request);
        if (startedAt == null) {
            startedAt = Instant.now();
        }
        boolean isDelegation = request.name().startsWith("delegate_to_");
        Integer latencyMs = toolExecution.duration() != null ? (int) toolExecution.duration().toMillis() : null;

        ObjectNode input = OBJECT_MAPPER.createObjectNode();
        input.put("name", request.name());
        input.set("arguments", parseArguments(request.arguments()));
        ObjectNode output = OBJECT_MAPPER.createObjectNode();
        output.put("result", toolExecution.result());

        traceRecorderPort.recordSpan(
                conversationId,
                childAgent.id(),
                executionContext.rootTraceId(),
                isDelegation ? TraceRecorderPort.SpanKind.DELEGATION : TraceRecorderPort.SpanKind.TOOL_CALL,
                input,
                output,
                latencyMs,
                null,
                startedAt);
    }

    private static JsonNode parseArguments(String argumentsJson) {
        try {
            return OBJECT_MAPPER.readTree(argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson);
        } catch (Exception e) {
            return OBJECT_MAPPER.createObjectNode();
        }
    }
}
