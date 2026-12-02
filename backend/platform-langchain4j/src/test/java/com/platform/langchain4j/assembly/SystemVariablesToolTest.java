package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.variables.ToolParamBindingResolver;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The read-only {@code system.*} namespace in tools: fresh per tool call (the port is asked again
 * for every call), a deep-frozen JS global, HTTP templates, {@code SYSTEM} param bindings and the
 * shared template engine.
 */
class SystemVariablesToolTest {

    private final ObjectMapper mapper = new ObjectMapper();

    /** Port whose system values change on every call: {@code turn} = call count. */
    private static final class CountingPort implements ToolVariablesPort {
        final AtomicInteger calls = new AtomicInteger();
        final ObjectMapper mapper = new ObjectMapper();
        final java.util.Map<String, JsonNode> saved = new java.util.HashMap<>();

        @Override
        public JsonNode loadSystemVariables(UUID conversationId, UUID environmentId) {
            int n = calls.incrementAndGet();
            ObjectNode node = mapper.createObjectNode();
            node.put("vf_now", "2030-01-02T03:04:0" + n + "Z");
            node.put("turn", n);
            node.putObject("nested").put("x", 1);
            return node;
        }

        @Override
        public JsonNode loadEnvironmentVariables(UUID environmentId) {
            return mapper.createObjectNode();
        }

        @Override
        public Map<String, String> loadSecretEnvironmentVariables(UUID environmentId) {
            return Map.of();
        }

        @Override
        public JsonNode loadConversationState(UUID conversationId) {
            return mapper.createObjectNode();
        }

        @Override
        public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
            saved.putAll(writes);
        }
    }

    private Tool tool(ToolKind kind, JsonNode binding) {
        return new Tool(UUID.randomUUID(), UUID.randomUUID(), "sys-tool", "tools/sys-tool/tool.yaml",
                kind, null, "test", binding, null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }

    private Tool js(String code) throws Exception {
        return tool(ToolKind.JAVASCRIPT, mapper.readTree(mapper.writeValueAsString(Map.of("code", code))));
    }

    @Test
    void jsSystemGlobal_isFreshPerCall() throws Exception {
        CountingPort port = new CountingPort();
        JsSandboxToolExecutor executor = new JsSandboxToolExecutor(js("system.vf_now + '#' + system.turn"), mapper, port,
                UUID.randomUUID());

        assertThat(executor.runForTest("{}").output()).isEqualTo("2030-01-02T03:04:01Z#1");
        assertThat(executor.runForTest("{}").output()).isEqualTo("2030-01-02T03:04:02Z#2");
    }

    @Test
    void jsSystemGlobal_isDeepFrozen_sloppyWritesIgnored() throws Exception {
        CountingPort port = new CountingPort();
        String code = """
                system.vf_now = 'hacked';
                system.extra = 1;
                delete system.turn;
                system.nested.x = 99;
                system = { vf_now: 'replaced' };
                [system.vf_now, system.extra === undefined, system.turn, system.nested.x, Object.isFrozen(system)];
                """;
        ToolTestOutcome outcome = new JsSandboxToolExecutor(js(code), mapper, port, UUID.randomUUID()).runForTest("{}");

        assertThat(outcome.success()).as(outcome.errorMessage()).isTrue();
        assertThat(outcome.output()).isEqualTo(List.of("2030-01-02T03:04:01Z", true, 1L, 1L, true));
    }

    @Test
    void jsSystemGlobal_strictModeMutationThrows_andNothingIsPersisted() throws Exception {
        CountingPort port = new CountingPort();
        String code = """
                'use strict';
                state.set('ok', 1);
                system.vf_now = 'hacked';
                """;
        ToolTestOutcome outcome = new JsSandboxToolExecutor(js(code), mapper, port, UUID.randomUUID()).runForTest("{}");

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.errorMessage()).contains("TypeError");
        assertThat(port.saved).isEmpty();
    }

    @Test
    void jsStateSet_rejectsReservedClockKeys() throws Exception {
        CountingPort port = new CountingPort();
        ToolTestOutcome outcome = new JsSandboxToolExecutor(js("state.set('__clock_override', '2020-01-01T00:00:00Z');"),
                mapper, port, UUID.randomUUID()).runForTest("{}");
        assertThat(outcome.success()).isFalse();
        assertThat(port.saved).isEmpty();
    }

    @Test
    void httpTemplates_readSystemFreshPerCall() throws Exception {
        List<String> paths = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().toString() + "|" + exchange.getRequestHeaders().getFirst("X-Turn"));
            byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        });
        server.start();
        try {
            JsonNode binding = mapper.readTree("""
                    {"url": "http://127.0.0.1:%d/at/{{system.vf_now}}", "method": "GET",
                     "headers": {"X-Turn": "{{system.turn}}"}}
                    """.formatted(server.getAddress().getPort()));
            CountingPort port = new CountingPort();
            HttpToolExecutor executor = new HttpToolExecutor(tool(ToolKind.HTTP, binding), mapper, port, UUID.randomUUID());
            assertThat(executor.runForTest("{}").success()).isTrue();
            assertThat(executor.runForTest("{}").success()).isTrue();
            assertThat(paths).containsExactly("/at/2030-01-02T03:04:01Z|1", "/at/2030-01-02T03:04:02Z|2");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void systemParamBinding_resolvesFreshValue_orFallback() throws Exception {
        CountingPort port = new CountingPort();
        JsonNode bindings = mapper.readTree("""
                {"when": {"source": "SYSTEM", "key": "vf_now"},
                 "missing": {"source": "SYSTEM", "key": "nope", "fallback": "n/a"},
                 "agentOwned": {"source": "AGENT"}}
                """);
        ObjectNode args = (ObjectNode) mapper.readTree("{\"when\":\"model guess\",\"agentOwned\":\"keep\"}");
        ToolParamBindingResolver.rewriteArguments(bindings, args, port, UUID.randomUUID(), UUID.randomUUID(), Map.of());
        assertThat(args.get("when").asText()).isEqualTo("2030-01-02T03:04:01Z");
        assertThat(args.get("missing").asText()).isEqualTo("n/a");
        assertThat(args.get("agentOwned").asText()).isEqualTo("keep");
        assertThat(port.calls.get()).isEqualTo(1);
        assertThat(ToolParamBindingResolver.nonAgentParamNames(bindings)).containsExactlyInAnyOrder("when", "missing");
    }

    @Test
    void templateEngine_systemNamespace() throws Exception {
        JsonNode system = mapper.readTree("{\"vf_date\":\"2030-01-02\",\"turn\":2}");
        assertThat(VariableResolver.render("Date {{system.vf_date}}, turn {{system.turn}}, x={{system.missing | default:\"-\"}}",
                null, null, null, system)).isEqualTo("Date 2030-01-02, turn 2, x=-");
        assertThat(VariableResolver.renderJson(mapper.readTree("{\"t\":\"{{system.turn}}\"}"), null, null, null, system))
                .isEqualTo(mapper.readTree("{\"t\":2}"));
        // Without system values the placeholder is simply missing (4-arg form is unchanged).
        assertThat(VariableResolver.render("[{{system.vf_date}}]", null, null, null)).isEqualTo("[]");
        assertThat(VariableResolver.validate("{{system.vf_now}}")).isEmpty();
    }
}
