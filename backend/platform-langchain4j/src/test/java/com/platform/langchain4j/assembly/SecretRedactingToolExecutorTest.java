package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.guard.ToolAccessContext;
import com.platform.langchain4j.guard.ToolAccessGuard;
import com.platform.langchain4j.observability.ToolSecretParamRegistry;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.service.tool.ToolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A secret resolved for a tool call and echoed back by the upstream (httpbin-style) must be
 * redacted from the string {@code ToolSpecFactoryImpl.executorFor}'s chain returns — that one
 * string is what reaches the model, the SSE {@code tool_call.end} event, tool-call history and the
 * exported TOOL span — while the real value still goes out on the wire.
 */
class SecretRedactingToolExecutorTest {

    private static final String TOKEN = "demo-orders-token-main";
    private static final String API_KEY = "k3y with spaces&symbols";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private volatile String receivedAuthorization;
    private volatile String receivedQuery;

    @BeforeEach
    void startEchoServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            receivedAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            receivedQuery = exchange.getRequestURI().getRawQuery();
            // Echo like httpbin /anything: headers, the raw URL and a JSON body field.
            String body = objectMapper.writeValueAsString(Map.of(
                    "headers", Map.of("Authorization", String.valueOf(receivedAuthorization)),
                    "url", "http://echo" + exchange.getRequestURI().toString(),
                    "json", Map.of("token", TOKEN)));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void echoedSecretHeaderBodyAndUrlEncodedSecretBindingAreRedacted() throws Exception {
        UUID envId = UUID.randomUUID();
        JsonNode binding = objectMapper.readTree("""
                {"url": "http://127.0.0.1:%d/anything/orders/{{input.orderId}}", "method": "GET",
                 "headers": {"Authorization": "Bearer {{vars.ORDERS_API_TOKEN}}"}}
                """.formatted(server.getAddress().getPort()));
        JsonNode paramBindings = objectMapper.readTree("{\"apiKey\":{\"source\":\"SECRET\",\"varKey\":\"UPSTREAM_KEY\"}}");
        Tool tool = tool(envId, binding, paramBindings);
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"ORDERS_API_TOKEN\":\"" + TOKEN + "\",\"UPSTREAM_KEY\":\"" + API_KEY + "\"}"),
                objectMapper.createObjectNode(),
                Set.of("ORDERS_API_TOKEN"));

        String result = executorFor(tool, port).execute(request(tool, "{\"orderId\":\"4821\"}"), null);

        // The real values went out on the wire...
        assertEquals("Bearer " + TOKEN, receivedAuthorization);
        assertTrue(receivedQuery.startsWith("apiKey="), receivedQuery);
        // ...but none of them come back.
        assertFalse(result.contains(TOKEN), result);
        assertFalse(result.contains(API_KEY), result);
        assertFalse(result.contains(java.net.URLEncoder.encode(API_KEY, StandardCharsets.UTF_8)), result);
        assertTrue(result.contains("Bearer [secret:ORDERS_API_TOKEN]"), result);
        assertTrue(result.contains("apiKey=[secret:UPSTREAM_KEY]"), result);
        assertTrue(result.contains("/anything/orders/4821"), "non-secret data is kept: " + result);
    }

    @Test
    void secretInThrownErrorMessageIsRedacted() throws Exception {
        UUID envId = UUID.randomUUID();
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"ORDERS_API_TOKEN\":\"" + TOKEN + "\"}"), objectMapper.createObjectNode(),
                Set.of("ORDERS_API_TOKEN"));
        ToolExecutor throwing = (req, mem) -> {
            throw new IllegalStateException("upstream 401 for token " + TOKEN,
                    new RuntimeException("cause also has " + TOKEN));
        };
        ToolExecutor executor = new SecretRedactingToolExecutor(throwing, port, envId, null);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> executor.execute(ToolExecutionRequest.builder().name("t").arguments("{}").build(), null));

        assertEquals("upstream 401 for token [secret:ORDERS_API_TOKEN]", thrown.getMessage());
        assertEquals(null, thrown.getCause());
    }

    @Test
    void returnedSecretFromJavascriptToolIsRedacted() throws Exception {
        UUID envId = UUID.randomUUID();
        JsonNode binding = objectMapper.readTree("{\"code\": \"({leak: 'x-' + vars.ORDERS_API_TOKEN})\"}");
        Tool tool = new Tool(UUID.randomUUID(), envId, "js-tool", "tools/js-tool/tool.yaml", ToolKind.JAVASCRIPT,
                null, "test", binding, null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"ORDERS_API_TOKEN\":\"" + TOKEN + "\"}"), objectMapper.createObjectNode(),
                Set.of("ORDERS_API_TOKEN"));

        String result = executorFor(tool, port).execute(request(tool, "{}"), null);

        assertEquals("{\"leak\":\"x-[secret:ORDERS_API_TOKEN]\"}", result);
    }

    private ToolExecutor executorFor(Tool tool, InMemoryToolVariablesPort port) {
        ToolSpecFactoryImpl factory = new ToolSpecFactoryImpl(null, new ToolAccessGuard(), port, new ToolSecretParamRegistry());
        ToolAccessContext context = new ToolAccessContext(UUID.randomUUID(), Set.of(tool.id()), null, Map.of(), Map.of());
        return factory.executorFor(tool, context);
    }

    private static ToolExecutionRequest request(Tool tool, String arguments) {
        return ToolExecutionRequest.builder().id("call-1").name(tool.slug()).arguments(arguments).build();
    }

    private static Tool tool(UUID envId, JsonNode binding, JsonNode paramBindings) {
        return new Tool(UUID.randomUUID(), envId, "lookup-order", "tools/lookup-order/tool.yaml", ToolKind.HTTP,
                null, "test", binding, paramBindings, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }
}
