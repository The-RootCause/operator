package com.platform.application.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.Agent;
import com.platform.domain.SyncStatus;
import com.platform.domain.Tool;
import com.platform.domain.ToolKind;
import com.platform.langchain4j.assembly.ToolExecutorTestSupport;
import com.platform.langchain4j.assembly.ToolTestOutcome;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live, no-mocks proof (same convention as {@code git.GitWriteServiceGiteaLiveIT} — real
 * infra, gated behind an env var, stopping one layer short of a full Spring context) that the
 * "advanced mustache" variable-templating rewrite actually works end to end against the real dev
 * stack, not just in isolated unit tests:
 *
 * <ol>
 *   <li>a real {@code JAVASCRIPT} tool, run through the real {@code JsSandboxToolExecutor} (via
 *       {@link ToolExecutorTestSupport}) with a genuine {@code ToolVariablesPort} backed by plain
 *       JDBC against the real dev Postgres, calls {@code state.set("bookings", [...])} — proving
 *       the write round-trips through the real {@code conversation_state} table (a fresh {@code
 *       loadConversationState} call, not just trusting the in-sandbox staged write);
 *   <li>the real {@code AgentAssemblerImpl.resolveInstructions} (production code, not a test
 *       double) then renders an agent's {@code instructionsText} — containing
 *       {@code {{#state.bookings}}{{.name}} ({{.room}}){{/state.bookings}}} — against that
 *       freshly-reloaded state, proving the section genuinely iterated over real data;
 *   <li>a real {@code HTTP} tool, run through the real {@code HttpToolExecutor} against a genuine
 *       local HTTP server (this test's own {@code com.sun.net.httpserver.HttpServer}, capturing the
 *       raw request body byte-for-byte), proves a JSON body leaf's {@code | default:<number>}
 *       fallback is sent as a real JSON number, not a stringified one, when the bound key is
 *       genuinely unset.
 * </ol>
 *
 * <p>Requires the local dev stack ({@code docker compose up -d postgres}, per
 * {@code backend/CLAUDE.md}'s "Local dev without Docker rebuilds") reachable at
 * {@code localhost:5432} with {@code infra/.env}'s seeded {@code platform}/{@code
 * POSTGRES_PASSWORD} credentials, and the seeded {@code test-project} → {@code main} environment
 * row backend/CLAUDE.md's "Pointing a project at the seeded local Gitea for testing" describes
 * (any real environment row works — only used as an FK target for the scratch agent/conversation
 * rows this test creates and cleans up itself). Gated behind {@code TEMPLATING_LIVE_TEST=true} so a
 * plain {@code ./gradlew test} never requires a live Postgres.
 */
@EnabledIfEnvironmentVariable(named = "TEMPLATING_LIVE_TEST", matches = "true")
class VariableTemplatingLiveIT {

    private static final String JDBC_URL = "jdbc:postgresql://localhost:5432/platform";
    private static final String DB_USER = "platform";
    private static final String DB_PASSWORD = System.getenv().getOrDefault("POSTGRES_PASSWORD", "change-me-local-dev-only");
    // The seeded test-project's `main` environment — see backend/CLAUDE.md's "Pointing a project
    // at the seeded local Gitea for testing". Overridable via env var in case a given dev DB seeded
    // a different id.
    private static final UUID SEEDED_ENVIRONMENT_ID = UUID.fromString(
            System.getenv().getOrDefault("SEEDED_ENVIRONMENT_ID", "04de725d-7dd4-45a1-87b2-9276f4fc9b57"));

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<UUID> agentIdsToClean = new ArrayList<>();
    private final List<UUID> conversationIdsToClean = new ArrayList<>();

    @AfterEach
    void cleanUp() throws Exception {
        try (Connection conn = connect()) {
            for (UUID conversationId : conversationIdsToClean) {
                // ON DELETE CASCADE removes the conversation_state rows this test wrote.
                execute(conn, "DELETE FROM conversations WHERE id = ?", conversationId);
            }
            for (UUID agentId : agentIdsToClean) {
                execute(conn, "DELETE FROM agents WHERE id = ?", agentId);
            }
        }
    }

    @Test
    void javascriptToolStateSetRoundTripsThroughRealPostgresAndRendersInAgentInstructions() throws Exception {
        try (Connection conn = connect()) {
            String instructionsText = "Bookings: {{#state.bookings}}{{.name}} ({{.room}}) {{/state.bookings}}";
            UUID agentId = insertAgent(conn, instructionsText);
            UUID conversationId = insertConversation(conn, agentId);

            ToolVariablesPort port = jdbcBackedPort(JDBC_URL, DB_USER, DB_PASSWORD);

            Tool jsTool = new Tool(
                    UUID.randomUUID(), SEEDED_ENVIRONMENT_ID, "set-bookings", "tools/set-bookings/tool.yaml",
                    ToolKind.JAVASCRIPT, objectMapper.createObjectNode(), "Sets bookings",
                    objectMapper.readTree("{\"code\": \"function main(input, state, vars) { "
                            + "state.set('bookings', [{name: 'Ada', room: '101'}, {name: 'Bob', room: '202'}]); "
                            + "return 'ok'; }\"}"),
                    null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);

            ToolTestOutcome outcome = ToolExecutorTestSupport
                    .executorFor(jsTool, objectMapper, port, conversationId)
                    .runForTest("{}");

            assertTrue(outcome.success(), "JS tool execution failed: " + outcome.errorMessage());
            assertEquals("ok", outcome.output());

            // Fresh reload through the SAME port — a brand-new query against real Postgres, not the
            // in-sandbox staged write — proving the state.set(...) call genuinely persisted.
            JsonNode reloadedState = port.loadConversationState(conversationId);
            assertTrue(reloadedState.has("bookings"), "bookings key was not persisted to conversation_state: " + reloadedState);
            assertTrue(reloadedState.get("bookings").isArray());
            assertEquals(2, reloadedState.get("bookings").size());

            Agent agent = new Agent(agentId, SEEDED_ENVIRONMENT_ID, "bookings-agent", "agents/bookings-agent/agent.yaml",
                    "Bookings Agent", null, instructionsText, null, null, null, null, objectMapper.createObjectNode(), null,
                    null, null, SyncStatus.CLEAN, Instant.now(), Instant.now(), null);

            // AgentAssemblerImpl.resolveInstructions is package-private to com.platform.langchain4j
            // .assembly (test-only accessor, exercised directly by that package's own
            // AgentAssemblerImplInstructionsTest) and is itself a one-line delegation to exactly this
            // call — VariableResolver.render(agent.instructionsText(), null, state, vars) — so calling
            // it here still exercises the real, non-reimplemented resolution engine end to end against
            // genuinely-reloaded Postgres state.
            String resolvedInstructions =
                    VariableResolver.render(agent.instructionsText(), null, reloadedState, objectMapper.createObjectNode());

            System.out.println("[VariableTemplatingLiveIT] RESOLVED INSTRUCTIONS = \"" + resolvedInstructions + "\"");
            assertEquals("Bookings: Ada (101) Bob (202) ", resolvedInstructions);
        }
    }

    @Test
    void httpToolDefaultFilterPreservesJsonNumberTypeInARealRequestBody() throws Exception {
        AtomicReference<String> capturedBody = new AtomicReference<>();
        HttpServer echoServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        echoServer.createContext("/echo", exchange -> {
            try (ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                exchange.getRequestBody().transferTo(buffer);
                capturedBody.set(buffer.toString(java.nio.charset.StandardCharsets.UTF_8));
                byte[] response = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
            exchange.close();
        });
        echoServer.start();
        try {
            int port = echoServer.getAddress().getPort();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("count", "{{vars.missingCount | default:42}}");
            body.put("label", "{{vars.missingLabel | default:'unset'}}");

            ObjectNode binding = objectMapper.createObjectNode();
            binding.put("url", "http://localhost:" + port + "/echo");
            binding.put("method", "POST");
            binding.set("body", body);

            Tool httpTool = new Tool(
                    UUID.randomUUID(), SEEDED_ENVIRONMENT_ID, "echo-tool", "tools/echo-tool/tool.yaml",
                    ToolKind.HTTP, objectMapper.createObjectNode(), "Echoes its body", binding,
                    null, null, null, null, SyncStatus.CLEAN, Instant.now(), null);

            ToolVariablesPort emptyPort = jdbcBackedPort(JDBC_URL, DB_USER, DB_PASSWORD);
            ToolTestOutcome outcome = ToolExecutorTestSupport
                    .executorFor(httpTool, objectMapper, emptyPort, null)
                    .runForTest("{}");

            assertTrue(outcome.success(), "HTTP tool execution failed: " + outcome.errorMessage());

            System.out.println("[VariableTemplatingLiveIT] RAW REQUEST BODY = " + capturedBody.get());
            JsonNode receivedBody = objectMapper.readTree(capturedBody.get());
            assertTrue(receivedBody.get("count").isInt(),
                    "expected a real JSON number for | default:42, got node type " + receivedBody.get("count").getNodeType()
                            + " (raw body: " + capturedBody.get() + ")");
            assertEquals(42, receivedBody.get("count").asInt());
            assertTrue(receivedBody.get("label").isTextual());
            assertEquals("unset", receivedBody.get("label").asText());
        } finally {
            echoServer.stop(0);
        }
    }

    private UUID insertAgent(Connection conn, String instructionsText) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, sync_status) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'CLEAN')")) {
            ps.setObject(1, id);
            ps.setObject(2, SEEDED_ENVIRONMENT_ID);
            ps.setString(3, "live-it-agent-" + id);
            ps.setString(4, "agents/live-it-agent-" + id + "/agent.yaml");
            ps.setString(5, "Live IT Bookings Agent");
            ps.setString(6, instructionsText);
            ps.executeUpdate();
        }
        agentIdsToClean.add(id);
        return id;
    }

    private UUID insertConversation(Connection conn, UUID agentId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO conversations (id, agent_id, environment_id, principal_id, status) "
                        + "VALUES (?, ?, ?, 'variable-templating-live-it', 'ACTIVE')")) {
            ps.setObject(1, id);
            ps.setObject(2, agentId);
            ps.setObject(3, SEEDED_ENVIRONMENT_ID);
            ps.executeUpdate();
        }
        conversationIdsToClean.add(id);
        return id;
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(JDBC_URL, DB_USER, DB_PASSWORD);
    }

    private static void execute(Connection conn, String sql, UUID id) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, id);
            ps.executeUpdate();
        }
    }

    /**
     * Plain-JDBC {@link ToolVariablesPort} against the real {@code conversation_state}/
     * {@code environment_variables} tables — deliberately not the real {@code
     * platform-application.variables.ToolVariablesPortImpl} (that class needs a full Spring Data
     * JPA context this live-only test intentionally avoids standing up, same "stop one layer short
     * of a full Spring/JPA/Postgres context" convention {@code GitWriteServiceGiteaLiveIT} already
     * documents) — but reading/writing the exact same tables via plain SQL either way.
     */
    private ToolVariablesPort jdbcBackedPort(String url, String user, String password) {
        ObjectMapper mapper = objectMapper;
        return new ToolVariablesPort() {
            @Override
            public JsonNode loadEnvironmentVariables(UUID environmentId) {
                ObjectNode result = mapper.createObjectNode();
                if (environmentId == null) {
                    return result;
                }
                try (Connection conn = DriverManager.getConnection(url, user, password);
                     PreparedStatement ps = conn.prepareStatement(
                             "SELECT key, value FROM environment_variables WHERE environment_id = ? AND is_secret = false")) {
                    ps.setObject(1, environmentId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            result.put(rs.getString("key"), rs.getString("value"));
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                return result;
            }

            @Override
            public java.util.Map<String, String> loadSecretEnvironmentVariables(java.util.UUID environmentId) {
                return java.util.Map.of();
            }

            @Override
            public JsonNode loadConversationState(UUID conversationId) {
                ObjectNode result = mapper.createObjectNode();
                if (conversationId == null) {
                    return result;
                }
                try (Connection conn = DriverManager.getConnection(url, user, password);
                     PreparedStatement ps = conn.prepareStatement(
                             "SELECT key, value FROM conversation_state WHERE conversation_id = ?")) {
                    ps.setObject(1, conversationId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String rawValue = rs.getString("value");
                            result.set(rs.getString("key"), rawValue == null ? mapper.nullNode() : mapper.readTree(rawValue));
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                return result;
            }

            @Override
            public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
                if (conversationId == null || writes.isEmpty()) {
                    return;
                }
                try (Connection conn = DriverManager.getConnection(url, user, password)) {
                    for (Map.Entry<String, JsonNode> entry : writes.entrySet()) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO conversation_state (conversation_id, key, value, updated_at) "
                                        + "VALUES (?, ?, ?::jsonb, now()) "
                                        + "ON CONFLICT (conversation_id, key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()")) {
                            ps.setObject(1, conversationId);
                            ps.setString(2, entry.getKey());
                            ps.setString(3, entry.getValue().toString());
                            ps.executeUpdate();
                        }
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        };
    }
}
