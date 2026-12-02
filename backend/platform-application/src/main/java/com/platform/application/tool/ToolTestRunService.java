package com.platform.application.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.assembly.JsConsoleEntry;
import com.platform.langchain4j.assembly.TestableToolExecutor;
import com.platform.langchain4j.assembly.ToolExecutorTestSupport;
import com.platform.langchain4j.assembly.ToolTestOutcome;
import com.platform.langchain4j.variables.SecretRedactor;
import com.platform.langchain4j.variables.ToolParamBindingResolver;
import com.platform.langchain4j.variables.ToolVariablesPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Backs {@code POST /api/v1/tools/test-run} — mirrors {@code ModelConnectionTestService}'s shape
 * (test a draft config end-to-end, before it's ever saved) but for a tool's {@code kind}/
 * {@code jsonSchema}/{@code implementationBinding} instead of a model config: builds an ephemeral,
 * never-persisted {@link Tool} directly from the request body, resolves the right
 * {@code HttpToolExecutor}/{@code JsSandboxToolExecutor} for its {@code kind} via {@link
 * ToolExecutorTestSupport}, and runs it — capturing timing/console/errors the same defensive way
 * {@code ModelConnectionTestService} does. Only {@code HTTP} and {@code JAVASCRIPT} are supported
 * here (the two kinds a platform user can define/test through this endpoint); every other {@link
 * ToolKind} is rejected with {@link IllegalArgumentException} (400 via {@code
 * GlobalExceptionHandler}).
 */
@Service
public class ToolTestRunService {

    private static final Logger log = LoggerFactory.getLogger(ToolTestRunService.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private final ToolVariablesPort toolVariablesPort;
    private final ObjectMapper objectMapper;

    public ToolTestRunService(ToolVariablesPort toolVariablesPort, ObjectMapper objectMapper) {
        this.toolVariablesPort = toolVariablesPort;
        this.objectMapper = objectMapper;
    }

    public TestRunResult run(
            ToolKind kind, JsonNode jsonSchema, JsonNode implementationBinding, JsonNode input,
            UUID environmentId, UUID conversationId) {
        return run(kind, jsonSchema, implementationBinding, null, input, environmentId, conversationId);
    }

    /**
     * Same as {@link #run(ToolKind, JsonNode, JsonNode, JsonNode, UUID, UUID)}, plus a draft tool's
     * own {@code paramBindings} (tool-level, git-backed default bindings — see {@code
     * Tool.paramBindings}'s javadoc). A draft/never-persisted test-run tool has no {@code tool.id()}
     * to key a grant off of, so only this tool-level layer applies here — there is no grant to merge
     * against (see {@code backend/platform-langchain4j/CLAUDE.md}'s "Per-grant parameter bindings"
     * section). Every secret environment variable's value and every {@code SECRET}-sourced binding's
     * resolved value (see {@code SecretRedactor}) is scrubbed from the returned {@link TestRunResult#output()}/{@link TestRunResult#error()}/console logs before this
     * method returns, so a test-run response never surfaces a secret environment variable's real
     * value to the caller even though it was used for the real outbound call.
     */
    public TestRunResult run(
            ToolKind kind, JsonNode jsonSchema, JsonNode implementationBinding, JsonNode paramBindings, JsonNode input,
            UUID environmentId, UUID conversationId) {
        if (kind != ToolKind.HTTP && kind != ToolKind.JAVASCRIPT) {
            throw new IllegalArgumentException(
                    "Tool kind " + kind + " is not supported by /api/v1/tools/test-run (only HTTP and JAVASCRIPT are)");
        }

        Tool draftTool = new Tool(
                UUID.randomUUID(), environmentId, "test-run", null, kind, jsonSchema, "Test run",
                implementationBinding, paramBindings, null, null, null, SyncStatus.CLEAN, Instant.now(), null);

        long startedAt = System.nanoTime();
        try {
            TestableToolExecutor executor =
                    ToolExecutorTestSupport.executorFor(draftTool, objectMapper, toolVariablesPort, conversationId);
            ObjectNode rawArgs = input == null || input.isNull() || !input.isObject()
                    ? objectMapper.createObjectNode()
                    : (ObjectNode) input.deepCopy();

            String argumentsJson;
            if (paramBindings != null && paramBindings.isObject() && paramBindings.size() > 0) {
                argumentsJson = ToolParamBindingResolver.rewriteArguments(
                        paramBindings, rawArgs, toolVariablesPort, environmentId, conversationId, Map.of()).toString();
            } else {
                argumentsJson = rawArgs.toString();
            }

            ToolTestOutcome outcome = executor.runForTest(argumentsJson);
            long durationMs = elapsedMs(startedAt);
            // Same redactor the live chat path applies (SecretRedactingToolExecutor): every secret
            // environment variable plus every SECRET-bound value, in raw/URL/base64/JSON forms —
            // the real values were used for the outbound call, never echoed back.
            SecretRedactor redactor = SecretRedactor.forToolCall(toolVariablesPort, environmentId, paramBindings);
            List<ConsoleEntry> consoleLogs = toConsoleEntries(outcome.consoleLogs()).stream()
                    .map(e -> new ConsoleEntry(e.level(), redactor.redact(e.message()), e.timestampMs()))
                    .toList();
            Object output = redactor.redactValue(outcome.output());
            // Redact before capping, so truncation can't cut a secret into an unrecognizable prefix.
            String error = cap(redactor.redact(outcome.errorMessage()));
            return new TestRunResult(outcome.success(), output, consoleLogs, durationMs, error);
        } catch (Exception e) {
            log.warn("Tool test-run failed unexpectedly for kind {}: {}", kind, e.toString(), e);
            SecretRedactor redactor = SecretRedactor.forToolCall(toolVariablesPort, environmentId, paramBindings);
            return new TestRunResult(
                    false, null, List.of(), elapsedMs(startedAt),
                    cap(redactor.redact(e.getClass().getSimpleName() + ": " + e.getMessage())));
        }
    }

    /** The real (resolved) plaintext value of every {@code names} field present in {@code args}. */
    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000;
    }

    private static List<ConsoleEntry> toConsoleEntries(List<JsConsoleEntry> entries) {
        return entries == null
                ? List.of()
                : entries.stream().map(e -> new ConsoleEntry(e.level(), e.message(), e.timestampMs())).toList();
    }

    private static String cap(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > MAX_ERROR_MESSAGE_LENGTH
                ? message.substring(0, MAX_ERROR_MESSAGE_LENGTH) + "…"
                : message;
    }

    public record TestRunResult(boolean success, Object output, List<ConsoleEntry> consoleLogs, long durationMs, String error) {
    }

    public record ConsoleEntry(String level, String message, long timestampMs) {
    }
}
