package com.platform.langchain4j.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.Agent;
import com.platform.domain.SubagentEdge;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.SubagentDelegationRequest;
import com.platform.langchain4j.variables.ToolVariablesPort;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that a failure in the delegated child-agent call (whether assembling the child or
 * running it to completion) never leaks the real exception's message/class name/stack trace into
 * the tool-call result handed back to the parent LLM — see {@code DelegatingSubagentTool.execute}'s
 * {@code sanitizedDelegationFailure()} helper, which mirrors the sanitize-and-log-server-side
 * pattern {@code assembly.ToolExecutionErrors} already applies to the other tool executors in this
 * module.
 */
class DelegatingSubagentToolTest {

    private static final String SENSITIVE_DETAIL =
            "java.sql.SQLException: ERROR: relation \"agents\" does not exist at "
                    + "/var/lib/postgres/data/base/16384, jdbc:postgresql://internal-db.corp:5432/platform "
                    + "user=platform_admin";

    /** No persistence module on this test's compile classpath — a trivial always-empty stand-in,
     * same role as {@code assembly.InMemoryToolVariablesPort} but local to this package since that
     * fixture is package-private to {@code assembly}. */
    private static final ToolVariablesPort EMPTY_VARIABLES_PORT = new ToolVariablesPort() {
        private final ObjectMapper objectMapper = new ObjectMapper();

        @Override
        public JsonNode loadEnvironmentVariables(java.util.UUID environmentId) {
            return objectMapper.createObjectNode();
        }

        @Override
        public java.util.Map<String, String> loadSecretEnvironmentVariables(java.util.UUID environmentId) {
            return java.util.Map.of();
        }

        @Override
        public JsonNode loadConversationState(java.util.UUID conversationId) {
            return objectMapper.createObjectNode();
        }

        @Override
        public void saveConversationState(java.util.UUID conversationId, java.util.Map<String, JsonNode> writes) {
            // no-op
        }
    };

    private final Agent childAgent = new Agent(UUID.randomUUID(),
            UUID.randomUUID(),
            "billing-lookup",
            "agents/billing-lookup/agent.yaml",
            "Billing Lookup",
            "Looks up billing records.",
            "You look up billing records.", null, null,
            UUID.randomUUID(),
            null,
            null, null,
            null,
            null,
            null,
            Instant.now(),
            Instant.now(), null);

    private final SubagentEdge edge = new SubagentEdge(
            UUID.randomUUID(), childAgent.id(), true, true, true, null, null, com.platform.domain.SubagentEdgeMode.DELEGATE);

    /** Configurable in-memory {@link ToolVariablesPort} for the templating tests below. */
    private static ToolVariablesPort variablesPort(JsonNode vars, JsonNode state) {
        return new ToolVariablesPort() {
            @Override
            public JsonNode loadEnvironmentVariables(UUID environmentId) {
                return vars;
            }

            @Override
            public java.util.Map<String, String> loadSecretEnvironmentVariables(java.util.UUID environmentId) {
                return java.util.Map.of();
            }

            @Override
            public JsonNode loadConversationState(UUID conversationId) {
                return state;
            }

            @Override
            public void saveConversationState(UUID conversationId, java.util.Map<String, JsonNode> writes) {
                // no-op
            }
        };
    }

    @Test
    void entryConditionResolvesVarsPlaceholderInToolDescription() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonNode vars = objectMapper.readTree("{\"escalationTeam\":\"billing\"}");
        SubagentEdge edgeWithEntryCondition = new SubagentEdge(
                UUID.randomUUID(), childAgent.id(), true, true, true,
                "the customer needs the {{vars.escalationTeam}} team", null, com.platform.domain.SubagentEdgeMode.DELEGATE);

        DelegatingSubagentTool tool = new DelegatingSubagentTool(
                childAgent, edgeWithEntryCondition, new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), request -> failingAssistant(),
                variablesPort(vars, objectMapper.createObjectNode()), UUID.randomUUID(), childAgent.environmentId(), null);

        String description = tool.specification().description();
        assertTrue(description.contains("the customer needs the billing team"), "description was: " + description);
    }

    @Test
    void exitConditionResolvesStateAndInputTaskPlaceholders() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonNode state = objectMapper.readTree("{\"priority\":\"urgent\"}");
        SubagentEdge edgeWithExitCondition = new SubagentEdge(
                UUID.randomUUID(), childAgent.id(), true, true, true,
                null, "priority is {{state.priority}} and the original task was: {{input.task}}", com.platform.domain.SubagentEdgeMode.DELEGATE);

        CapturingAssistant capturingAssistant = new CapturingAssistant();
        DelegatingSubagentTool tool = new DelegatingSubagentTool(
                childAgent, edgeWithExitCondition, new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), request -> capturingAssistant,
                variablesPort(objectMapper.createObjectNode(), state), UUID.randomUUID(), childAgent.environmentId(), null);

        invoke(tool, "Look up invoice #123");

        assertTrue(capturingAssistant.capturedTask.contains("priority is urgent"), "task was: " + capturingAssistant.capturedTask);
        assertTrue(capturingAssistant.capturedTask.contains("the original task was: Look up invoice #123"),
                "task was: " + capturingAssistant.capturedTask);
    }

    @Test
    void passesTheCustomersRawMessageToTheDelegatedChild() throws Exception {
        java.util.concurrent.atomic.AtomicReference<ExecutionContext> childContext = new java.util.concurrent.atomic.AtomicReference<>();
        ExecutionContext root = new ExecutionContext(java.util.Map.of("message",
                com.fasterxml.jackson.databind.node.TextNode.valueOf("Ich möchte mit einem Menschen sprechen")));
        DelegatingSubagentTool tool = new DelegatingSubagentTool(childAgent, edge, root, request -> {
            childContext.set(request.executionContext());
            return new CapturingAssistant();
        }, EMPTY_VARIABLES_PORT, UUID.randomUUID(), childAgent.environmentId(), null);

        invoke(tool, "Escalate: the customer wants a human");

        ExecutionContext child = childContext.get();
        org.junit.jupiter.api.Assertions.assertEquals("Escalate: the customer wants a human",
                child.callerInputs().get("task").asText());
        org.junit.jupiter.api.Assertions.assertEquals("Ich möchte mit einem Menschen sprechen", child.customerMessage());
        org.junit.jupiter.api.Assertions.assertEquals("Ich möchte mit einem Menschen sprechen",
                child.callerInputs().get(ExecutionContext.CUSTOMER_MESSAGE_KEY).asText());

        // Without a customer message (e.g. a test run), the child gets only its task, as before.
        DelegatingSubagentTool bare = new DelegatingSubagentTool(childAgent, edge, new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH), request -> {
            childContext.set(request.executionContext());
            return new CapturingAssistant();
        }, EMPTY_VARIABLES_PORT, UUID.randomUUID(), childAgent.environmentId(), null);
        invoke(bare, "Look up invoice");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("task"), childContext.get().callerInputs().keySet());
        org.junit.jupiter.api.Assertions.assertNull(childContext.get().customerMessage());
    }

    private static final class CapturingAssistant implements Assistant {
        private String capturedTask;

        @Override
        public TokenStream chat(String userMessage) {
            this.capturedTask = userMessage;
            return new SucceedingTokenStream();
        }

        @Override
        public TokenStream chatWithContents(List<dev.langchain4j.data.message.Content> contents) {
            return new SucceedingTokenStream();
        }
    }

    /** A minimal {@link TokenStream} that completes successfully with no partial-response text. */
    private static final class SucceedingTokenStream implements TokenStream {

        @Override
        public TokenStream onPartialResponse(Consumer<String> partialResponseHandler) {
            return this;
        }

        @Override
        public TokenStream onRetrieved(Consumer<List<Content>> contentsHandler) {
            return this;
        }

        @Override
        public TokenStream onToolExecuted(Consumer<ToolExecution> toolExecutedHandler) {
            return this;
        }

        private Consumer<ChatResponse> onCompleteResponse;

        @Override
        public TokenStream onCompleteResponse(Consumer<ChatResponse> completeResponseHandler) {
            this.onCompleteResponse = completeResponseHandler;
            return this;
        }

        @Override
        public TokenStream onError(Consumer<Throwable> errorHandler) {
            return this;
        }

        @Override
        public TokenStream ignoreErrors() {
            return this;
        }

        @Override
        public void start() {
            onCompleteResponse.accept(null);
        }
    }

    @Test
    void sanitizesExceptionWhenAssemblingTheChildAgentFails() throws Exception {
        DelegatingSubagentTool tool = new DelegatingSubagentTool(
                childAgent,
                edge,
                new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH),
                request -> {
                    throw new RuntimeException(SENSITIVE_DETAIL);
                },
                EMPTY_VARIABLES_PORT,
                UUID.randomUUID(),
                childAgent.environmentId(),
                null);

        String result = invoke(tool, "Look up invoice #123");

        assertFalse(result.contains(SENSITIVE_DETAIL), "leaked the raw exception message: " + result);
        assertFalse(result.contains("RuntimeException"), "leaked the exception class name: " + result);
        assertFalse(result.contains("java.sql"), "leaked internal SQL detail: " + result);
        assertTrue(
                result.contains(childAgent.slug()),
                "expected the sanitized message to still name the child agent: " + result);
        assertTrue(result.startsWith("Error: delegation to subagent"), "unexpected message shape: " + result);
    }

    @Test
    void sanitizesExceptionWhenRunningTheChildAgentFails() throws Exception {
        DelegatingSubagentTool tool = new DelegatingSubagentTool(
                childAgent,
                edge,
                new ExecutionContext(ExecutionContext.DEFAULT_MAX_DELEGATION_DEPTH),
                request -> failingAssistant(),
                EMPTY_VARIABLES_PORT,
                UUID.randomUUID(),
                childAgent.environmentId(),
                null);

        String result = invoke(tool, "Look up invoice #123");

        assertFalse(result.contains(SENSITIVE_DETAIL), "leaked the raw exception message: " + result);
        assertFalse(result.contains("RuntimeException"), "leaked the exception class name: " + result);
        assertFalse(result.contains("java.sql"), "leaked internal SQL detail: " + result);
        assertTrue(
                result.contains(childAgent.slug()),
                "expected the sanitized message to still name the child agent: " + result);
        assertTrue(result.startsWith("Error: delegation to subagent"), "unexpected message shape: " + result);
    }

    private static String invoke(DelegatingSubagentTool tool, String task) throws Exception {
        ToolExecutor executor = tool.executor();
        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .name(tool.toolName())
                .arguments("{\"task\":\"" + task + "\"}")
                .build();
        return executor.execute(request, "memory-id");
    }

    private static Assistant failingAssistant() {
        return new Assistant() {
            @Override
            public TokenStream chat(String userMessage) {
                return new FailingTokenStream();
            }

            @Override
            public TokenStream chatWithContents(List<dev.langchain4j.data.message.Content> contents) {
                return new FailingTokenStream();
            }
        };
    }

    /**
     * A minimal {@link TokenStream} whose {@link #start()} immediately signals failure via the
     * registered {@code onError} consumer with a distinctive, sensitive-looking exception message —
     * exercising {@code DelegatingSubagentTool.runToCompletion}'s own error path.
     */
    private static final class FailingTokenStream implements TokenStream {

        private Consumer<Throwable> onError;

        @Override
        public TokenStream onPartialResponse(Consumer<String> partialResponseHandler) {
            return this;
        }

        @Override
        public TokenStream onRetrieved(Consumer<List<Content>> contentsHandler) {
            return this;
        }

        @Override
        public TokenStream onToolExecuted(Consumer<ToolExecution> toolExecutedHandler) {
            return this;
        }

        @Override
        public TokenStream onCompleteResponse(Consumer<ChatResponse> completeResponseHandler) {
            return this;
        }

        @Override
        public TokenStream onError(Consumer<Throwable> errorHandler) {
            this.onError = errorHandler;
            return this;
        }

        @Override
        public TokenStream ignoreErrors() {
            return this;
        }

        @Override
        public void start() {
            onError.accept(new RuntimeException(SENSITIVE_DETAIL));
        }
    }
}
