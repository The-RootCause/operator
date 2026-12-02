package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises the real {@code implementationBinding} shape end to end against a live (loopback)
 * HTTP server: templated headers/url/body actually get substituted from {@code vars}/{@code state}/
 * {@code input}, and the full common verb set is dispatched correctly.
 */
class HttpToolExecutorTest {

    private HttpServer server;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile String lastMethod;
    private volatile String lastPath;
    private volatile String lastAuthHeader;
    private volatile String lastBody;
    private volatile String lastContentType;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastMethod = exchange.getRequestMethod();
            lastPath = exchange.getRequestURI().toString();
            lastAuthHeader = exchange.getRequestHeaders().getFirst("Authorization");
            lastContentType = exchange.getRequestHeaders().getFirst("Content-Type");
            lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void substitutesTemplatedHeaderFromVars() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/items/{{input.id}}", "method": "GET", "headers": {"Authorization": "Bearer {{vars.apiKey}}"}}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"apiKey\":\"secret123\"}"), objectMapper.createObjectNode());
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, null);

        ToolTestOutcome outcome = executor.runForTest("{\"id\":\"42\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("Bearer secret123", lastAuthHeader);
        assertEquals("GET", lastMethod);
        assertTrue(lastPath.startsWith("/items/42"));
    }

    @Test
    void sendsTemplatedJsonBodyForPost() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/create", "method": "POST", "body": {"name": "{{input.name}}", "owner": "{{vars.owner}}"}}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"owner\":\"alice\"}"), objectMapper.createObjectNode());
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, null);

        ToolTestOutcome outcome = executor.runForTest("{\"name\":\"widget\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("POST", lastMethod);
        var sentBody = objectMapper.readTree(lastBody);
        assertEquals("widget", sentBody.get("name").asText());
        assertEquals("alice", sentBody.get("owner").asText());
    }

    /** Runs a POST whose JSON body template is stored as a JSON string (how the editor saves text). */
    private String postWithTextBody(String bodyText, String argumentsJson) throws Exception {
        var binding = objectMapper.createObjectNode();
        binding.put("url", baseUrl() + "/text-body");
        binding.put("method", "POST");
        binding.put("body", bodyText);
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);
        ToolTestOutcome outcome = executor.runForTest(argumentsJson);
        assertTrue(outcome.success(), outcome.errorMessage());
        return lastBody;
    }

    @Test
    void textJsonObjectBodyIsSentAsRealJsonObject() throws Exception {
        String sent = postWithTextBody("{\"id\": \"{{input.id}}\", \"count\": 3}", "{\"id\":\"a-1\"}");

        var parsed = objectMapper.readTree(sent);
        assertTrue(parsed.isObject(), "expected a JSON object, got: " + sent);
        assertEquals("a-1", parsed.get("id").asText());
        assertEquals(3, parsed.get("count").asInt());
        assertEquals("application/json", lastContentType);
    }

    @Test
    void textJsonArrayBodyIsSentAsRealJsonArray() throws Exception {
        String sent = postWithTextBody("[{\"sku\": \"{{input.sku}}\"}, 2]", "{\"sku\":\"x9\"}");

        var parsed = objectMapper.readTree(sent);
        assertTrue(parsed.isArray(), "expected a JSON array, got: " + sent);
        assertEquals("x9", parsed.get(0).get("sku").asText());
        assertEquals(2, parsed.get(1).asInt());
    }

    @Test
    void plainTextBodyStaysAJsonString() throws Exception {
        String sent = postWithTextBody("hello {{input.name}}", "{\"name\":\"world\"}");

        assertEquals("\"hello world\"", sent);
    }

    @Test
    void invalidJsonTextBodyKeepsPreviousStringBehaviour() throws Exception {
        String sent = postWithTextBody("{not json: {{input.v}} }", "{\"v\":\"1\"}");

        var parsed = objectMapper.readTree(sent);
        assertTrue(parsed.isTextual(), "invalid JSON text must not be reinterpreted: " + sent);
        assertEquals("{not json: 1 }", parsed.asText());
    }

    @Test
    void defaultsToRawArgumentsAsBodyWhenNoBodyTemplateGiven() throws Exception {
        var binding = objectMapper.readTree("{\"url\": \"%s/echo\", \"method\": \"PUT\"}".formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"foo\":\"bar\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("PUT", lastMethod);
        assertEquals("bar", objectMapper.readTree(lastBody).get("foo").asText());
    }

    @Test
    void parsesJsonResponseBodyIntoOutput() throws Exception {
        var binding = objectMapper.readTree("{\"url\": \"%s/status\"}".formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertTrue(outcome.output() instanceof java.util.Map);
        assertEquals(Boolean.TRUE, ((java.util.Map<?, ?>) outcome.output()).get("ok"));
    }

    @Test
    void encodesFormUrlencodedBodyFromTemplate() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/submit", "method": "POST", "bodyType": "FORM_URLENCODED",
                 "body": {"name": "{{input.name}}", "region": "{{vars.region}}"}}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = new InMemoryToolVariablesPort(
                objectMapper.readTree("{\"region\":\"eu-west\"}"), objectMapper.createObjectNode());
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, null);

        ToolTestOutcome outcome = executor.runForTest("{\"name\":\"a b\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("application/x-www-form-urlencoded", lastContentType);
        assertEquals("name=a+b&region=eu-west", lastBody);
    }

    @Test
    void formUrlencodedFallsBackToRawArgumentsWhenNoBodyTemplateGiven() throws Exception {
        var binding = objectMapper.readTree(
                "{\"url\": \"%s/submit\", \"method\": \"POST\", \"bodyType\": \"FORM_URLENCODED\"}".formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"foo\":\"bar\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("application/x-www-form-urlencoded", lastContentType);
        assertEquals("foo=bar", lastBody);
    }

    @Test
    void sendsRawTextBodyWithConfiguredContentType() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/xml", "method": "POST", "bodyType": "RAW", "bodyContentType": "application/xml",
                 "body": "<order id=\\"{{input.id}}\\"/>"}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"id\":\"42\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("application/xml", lastContentType);
        assertEquals("<order id=\"42\"/>", lastBody);
    }

    @Test
    void rawBodyDefaultsToTextPlainContentType() throws Exception {
        var binding = objectMapper.readTree(
                "{\"url\": \"%s/raw\", \"method\": \"POST\", \"bodyType\": \"RAW\", \"body\": \"hello {{input.name}}\"}"
                        .formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"name\":\"world\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("text/plain", lastContentType);
        assertEquals("hello world", lastBody);
    }

    @Test
    void sendsNoBodyAtAllForBodyTypeNone() throws Exception {
        var binding = objectMapper.readTree(
                "{\"url\": \"%s/ping\", \"method\": \"POST\", \"bodyType\": \"NONE\"}".formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, null);
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"foo\":\"bar\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("", lastBody);
        // No Content-Type default is set for NONE — a body-less request has nothing to type.
        assertTrue(lastContentType == null || lastContentType.isBlank());
    }

    @Test
    void mapsResponseFieldIntoConversationState() throws Exception {
        server.createContext("/order-status", exchange -> {
            byte[] response = "{\"order\":{\"status\":\"PAID\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        });
        var binding = objectMapper.readTree("""
                {"url": "%s/order-status", "responseMapping": [{"responsePath": "order.status", "stateKey": "orderStatus"}]}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = InMemoryToolVariablesPort.empty();
        UUID conversationId = UUID.randomUUID();
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, conversationId);

        ToolTestOutcome outcome = executor.runForTest("{}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("PAID", port.savedWrites.get(conversationId).get("orderStatus").asText());
    }

    @Test
    void usesFallbackWhenResponseMappingPathIsMissing() throws Exception {
        server.createContext("/order-status-missing", exchange -> {
            byte[] response = "{\"order\":{}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        });
        var binding = objectMapper.readTree("""
                {"url": "%s/order-status-missing",
                 "responseMapping": [{"responsePath": "order.status", "stateKey": "orderStatus", "fallback": "UNKNOWN"}]}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = InMemoryToolVariablesPort.empty();
        UUID conversationId = UUID.randomUUID();
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, conversationId);

        ToolTestOutcome outcome = executor.runForTest("{}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("UNKNOWN", port.savedWrites.get(conversationId).get("orderStatus").asText());
    }

    @Test
    void skipsWriteWhenResponseMappingPathIsMissingAndNoFallbackGiven() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/status", "responseMapping": [{"responsePath": "nope.notThere", "stateKey": "orderStatus"}]}
                """.formatted(baseUrl()));
        Tool tool = draftTool(ToolKind.HTTP, binding, UUID.randomUUID());
        var port = InMemoryToolVariablesPort.empty();
        UUID conversationId = UUID.randomUUID();
        HttpToolExecutor executor = new HttpToolExecutor(tool, objectMapper, port, conversationId);

        ToolTestOutcome outcome = executor.runForTest("{}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertTrue(!port.savedWrites.containsKey(conversationId) || port.savedWrites.get(conversationId).isEmpty());
    }

    @Test
    void getDoesNotRepeatPathBoundInputAsQueryParam() throws Exception {
        // `/anything/{{input.city}}` must be called as `/anything/Paris`, not `?city=Paris`.
        var binding = objectMapper.readTree("""
                {"url": "%s/anything/{{input.city}}", "method": "GET"}
                """.formatted(baseUrl()));
        HttpToolExecutor executor = new HttpToolExecutor(
                draftTool(ToolKind.HTTP, binding, null), objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"city\":\"Paris\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("/anything/Paris", lastPath);
    }

    @Test
    void getAppendsOnlyInputsNotConsumedByUrlOrHeaderTemplates() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/orders/{{input.orderId}}?expand={{input.expand | default:\\"none\\"}}", "method": "GET",
                 "headers": {"X-Tenant": "{{input.tenant}}"}}
                """.formatted(baseUrl()));
        HttpToolExecutor executor = new HttpToolExecutor(
                draftTool(ToolKind.HTTP, binding, null), objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest(
                "{\"orderId\":\"A-1042\",\"expand\":\"items\",\"tenant\":\"acme\",\"verbose\":true}");

        assertTrue(outcome.success(), outcome.errorMessage());
        // Unreferenced `verbose` keeps the backwards-compatible append; consumed ones don't repeat.
        assertEquals("/orders/A-1042?expand=items&verbose=true", lastPath);
    }

    @Test
    void deleteWithAllInputsConsumedSendsNoQueryString() throws Exception {
        var binding = objectMapper.readTree("""
                {"url": "%s/items/{{input.id}}", "method": "DELETE"}
                """.formatted(baseUrl()));
        HttpToolExecutor executor = new HttpToolExecutor(
                draftTool(ToolKind.HTTP, binding, null), objectMapper, InMemoryToolVariablesPort.empty(), null);

        ToolTestOutcome outcome = executor.runForTest("{\"id\":\"7\"}");

        assertTrue(outcome.success(), outcome.errorMessage());
        assertEquals("DELETE", lastMethod);
        assertEquals("/items/7", lastPath);
    }

    private static Tool draftTool(ToolKind kind, com.fasterxml.jackson.databind.JsonNode binding, UUID environmentId) {
        return new Tool(UUID.randomUUID(), environmentId, "test-tool", "tools/test-tool/tool.yaml", kind,
                null, "test", binding, null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);
    }
}
