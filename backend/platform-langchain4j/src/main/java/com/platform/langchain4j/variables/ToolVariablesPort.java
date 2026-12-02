package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.Map;
import java.util.UUID;

/**
 * The seam through which {@code HttpToolExecutor}/{@code JsSandboxToolExecutor} (this module,
 * which never touches Postgres directly — see this module's own {@code CLAUDE.md}) reach the two
 * persisted variable sources a tool call can read: environment-scoped {@code vars} and
 * conversation-scoped {@code state}. {@code input} needs no port — it's just the LLM's tool-call
 * arguments, already in hand as {@link dev.langchain4j.agent.tool.ToolExecutionRequest#arguments()}.
 *
 * <p>Implemented in {@code platform-application} against real repositories
 * ({@code com.platform.application.variables.ToolVariablesPortImpl}) — the same
 * define-the-port-here/implement-it-in-platform-application inversion this codebase already uses
 * for {@code platform-syncintegration}'s {@code EnvironmentLookup} and {@code platform-github-sync}'s
 * {@code GitHubInstallationResolver}
 * (see {@code platform-application}'s own {@code CLAUDE.md}), so this module stays framework/
 * persistence-agnostic while still getting real data at call time.
 */
public interface ToolVariablesPort {

    /**
     * All {@code environment_variables} rows for {@code environmentId}, keyed by {@code key}, with
     * {@code is_secret} rows already decrypted to their real plaintext value (this is the one place
     * in the system a secret variable's real value is allowed to exist in memory — never returned
     * from a controller). Returns an empty object node (never {@code null}) when
     * {@code environmentId} is {@code null} or has no rows.
     */
    JsonNode loadEnvironmentVariables(UUID environmentId);

    /**
     * The decrypted values of only the {@code is_secret} {@code environment_variables} rows for
     * {@code environmentId}, keyed by {@code key} — what {@link SecretRedactor} scrubs out of a tool
     * result before it reaches the model, the SSE stream, tool-call history or a trace span. The
     * real values are still used for the outbound call itself; this exists only so callers know
     * <i>which</i> resolved values must never be echoed back. Empty (never {@code null}) when
     * {@code environmentId} is {@code null} or has no secret rows. Deliberately abstract (no
     * empty default): an implementation that forgets it would silently disable redaction.
     */
    Map<String, String> loadSecretEnvironmentVariables(UUID environmentId);

    /**
     * All {@code conversation_state} rows for {@code conversationId} as of the start of this tool
     * call, keyed by {@code key}. Returns an empty object node (never {@code null}) when
     * {@code conversationId} is {@code null}.
     */
    JsonNode loadConversationState(UUID conversationId);

    /**
     * The read-only {@code system.*} namespace ({@code com.platform.domain.SystemVariables}),
     * computed <b>fresh on every call</b> from the conversation's clock (wall clock, or its replay
     * clock pin) — never stored in {@code conversation_state}. Callers load it once per message
     * (prompt templates), once per tool call (HTTP templates, JS {@code system} global,
     * {@code SYSTEM} param bindings). {@code conversationId} may be {@code null} (a standalone tool
     * test-run): time values then use the wall clock. Default: an empty object (no system
     * variables), so test doubles need not implement it.
     */
    default JsonNode loadSystemVariables(UUID conversationId, UUID environmentId) {
        return JsonNodeFactory.instance.objectNode();
    }

    /**
     * Persists a JavaScript tool's staged {@code state.set(key, value)} writes back to
     * {@code conversation_state} — called once, after the tool call completes successfully. A
     * no-op when {@code conversationId} is {@code null} or {@code writes} is empty (test-running a
     * tool standalone with no conversation to attach state to).
     */
    void saveConversationState(UUID conversationId, Map<String, JsonNode> writes);
}
