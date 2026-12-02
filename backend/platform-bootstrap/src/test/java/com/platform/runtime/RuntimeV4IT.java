package com.platform.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.RuntimeApiKeyService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.runtime.RuntimeFileService;
import com.platform.application.runtime.RuntimeSessionService;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Voiceflow V4 session runtime end to end on a real server port (real HTTP, raw SSE bytes),
 * real Postgres and a mocked OpenAI-compatible provider ({@code ConversationInitialStateIT}'s
 * JDK {@code HttpServer} pattern) that streams its reply in two chunks and records every request
 * body. A second local HTTP server receives the lifecycle webhooks.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.public-base-url=http://app.test",
        "platform.webhooks.allow-private-targets=true",
        "platform.runtime.session.sweeper-enabled=false",
        "platform.runtime.files.max-bytes=300000",
        "platform.state.schema-detection.async=false"})
class RuntimeV4IT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static HttpServer provider;
    static HttpServer hooks;
    static final List<String> chatBodies = new CopyOnWriteArrayList<>();
    static final List<String> hookBodies = new CopyOnWriteArrayList<>();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired UserAccountService users;
    @Autowired OrganizationService orgs;
    @Autowired JdbcTemplate jdbc;
    @Autowired RuntimeApiKeyService runtimeApiKeys;
    @Autowired RuntimeSessionService sessionService;
    @Autowired RuntimeFileService fileService;
    @Autowired AesGcmCipher cipher;

    final HttpClient http = HttpClient.newHttpClient();
    UUID projectId;
    UUID mainEnv;
    UUID stagingEnv;
    UUID agentId;
    UUID stagingAgentId;
    UUID orgId;
    String key;
    String otherKey;
    UUID otherProjectId;

    @BeforeAll
    static void startServers() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            chatBodies.add(body);
            List<String> chunks = body.contains("SHOW_IMAGE")
                    ? List.of("Look: ", "![chart](https://img.test/chart.png)")
                    : List.of("Hello", " there");
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                for (String chunk : chunks) {
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":" + quote(chunk) + "},\"finish_reason\":null}]}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n").getBytes(StandardCharsets.UTF_8));
                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        provider.start();
        hooks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hooks.createContext("/hook", ex -> {
            hookBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        hooks.start();
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @AfterAll
    static void stopServers() {
        provider.stop(0);
        hooks.stop(0);
    }

    @BeforeEach
    void setUp() {
        chatBodies.clear();
        hookBodies.clear();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var owner = users.createUser("v4-" + suffix, "v4-" + suffix + "@acme.test", "Owner", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "v4-acme-" + suffix, null, owner.id());
        orgId = org.id();
        projectId = UUID.randomUUID();
        otherProjectId = UUID.randomUUID();
        mainEnv = UUID.randomUUID();
        stagingEnv = UUID.randomUUID();
        agentId = UUID.randomUUID();
        stagingAgentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, orgId, "bot-" + suffix);
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Other', ?)", otherProjectId, orgId, "o-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'Production', 'main', true)",
                mainEnv, projectId);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'Staging', 'staging', false)",
                stagingEnv, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, orgId, cipher.encrypt("good-key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + provider.getAddress().getPort() + "/v1\"}", apiKeyId);
        for (UUID[] pair : new UUID[][]{{agentId, mainEnv}, {stagingAgentId, stagingEnv}}) {
            jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                    + "VALUES (?, ?, 'oracle', 'agents/oracle/agent.yaml', 'Oracle', 'Customer: {{state.customer_name}}.', ?)",
                    pair[0], pair[1], modelConfigId);
            jdbc.update("UPDATE environments SET main_agent_id = ? WHERE id = ?", pair[0], pair[1]);
        }
        jdbc.update("INSERT INTO state_variable_declarations (environment_id, key, type) VALUES (?, 'tier', 'NUMBER')", mainEnv);
        for (UUID env : List.of(mainEnv, stagingEnv)) {
            jdbc.update("INSERT INTO webhook_subscriptions (environment_id, url, secret, event_types) VALUES (?, ?, ?, ?::jsonb)",
                    env, "http://127.0.0.1:" + hooks.getAddress().getPort() + "/hook", cipher.encryptToBase64("whsec"),
                    "[\"runtime.session.start\",\"runtime.session.end\",\"conversation.ended\"]");
        }
        key = runtimeApiKeys.issue(projectId, "rt").plaintextValue();
        otherKey = runtimeApiKeys.issue(otherProjectId, "other").plaintextValue();
    }

    // ---------------------------------------------------------------------------------------------
    // HTTP helpers

    record Res(int status, JsonNode body, String raw, java.net.http.HttpHeaders headers) {
    }

    Res post(String path, String auth, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : json.writeValueAsString(body)));
        if (auth != null) {
            b.header("Authorization", auth);
        }
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Res(r.statusCode(), r.body().isBlank() || !r.body().trim().startsWith("{") ? null : json.readTree(r.body()),
                r.body(), r.headers());
    }

    Res get(String path) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.ISO_8859_1));
        return new Res(r.statusCode(), null, r.body(), r.headers());
    }

    JsonNode createSession(String envRef, String userId) throws Exception {
        return createSession(envRef, userId, null);
    }

    JsonNode createSession(String envRef, String userId, Map<String, Object> variables) throws Exception {
        String path = envRef == null ? "/v4/sessions/" + projectId : "/v4/sessions/" + projectId + "/environments/" + envRef;
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("userID", userId);
        if (variables != null) {
            body.put("variables", variables);
        }
        Res res = post(path, key, body);
        assertThat(res.status()).as(res.raw()).isEqualTo(200);
        return res.body();
    }

    Res interact(String sessionKey, String action) throws Exception {
        return post("/v4/interact", sessionKey, "{\"action\":" + action + "}");
    }

    UUID sessionEnv(String transcriptId) {
        return jdbc.queryForObject("SELECT environment_id FROM runtime_sessions WHERE conversation_id = ?", UUID.class,
                UUID.fromString(transcriptId));
    }

    List<JsonNode> hooksOfType(String type, int atLeast) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            List<JsonNode> matching = new ArrayList<>();
            for (String body : hookBodies) {
                JsonNode node = json.readTree(body);
                if (type.equals(node.path("type").asText())) {
                    matching.add(node);
                }
            }
            if (matching.size() >= atLeast || System.currentTimeMillis() > deadline) {
                return matching;
            }
            Thread.sleep(100);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Sessions

    @Test
    void createSession_byEnvIdAndAlias_shapes_versionId_andStartWebhook() throws Exception {
        JsonNode byId = createSession(mainEnv.toString(), "customer-1");
        assertThat(byId.path("sessionKey").asText()).matches("vf_sess_[0-9A-Za-z]{43}");
        assertThat(byId.path("versionID").asText()).startsWith("v_");
        assertThat(sessionEnv(byId.path("transcriptID").asText())).isEqualTo(mainEnv);
        assertThat(jdbc.queryForObject("SELECT agent_id FROM conversations WHERE id = ?", UUID.class,
                UUID.fromString(byId.path("transcriptID").asText()))).isEqualTo(agentId);
        // The raw key is never stored.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runtime_sessions WHERE session_key_hash = ?", Integer.class,
                byId.path("sessionKey").asText())).isZero();

        JsonNode byBranch = createSession("STAGING", "customer-2");
        assertThat(sessionEnv(byBranch.path("transcriptID").asText())).isEqualTo(stagingEnv);
        JsonNode byName = createSession("production", "customer-3");
        assertThat(sessionEnv(byName.path("transcriptID").asText())).isEqualTo(mainEnv);
        // Same content → same versionID; another env → a different one.
        assertThat(byName.path("versionID").asText()).isEqualTo(byId.path("versionID").asText());
        assertThat(byBranch.path("versionID").asText()).isNotEqualTo(byId.path("versionID").asText());

        List<JsonNode> starts = hooksOfType("runtime.session.start", 3);
        assertThat(starts).hasSizeGreaterThanOrEqualTo(3);
        JsonNode data = starts.stream().filter(h -> h.path("data").path("transcriptID").asText()
                .equals(byId.path("transcriptID").asText())).findFirst().orElseThrow().path("data");
        assertThat(data.path("environmentID").asText()).isEqualTo(mainEnv.toString());
        assertThat(data.path("versionID").asText()).isEqualTo(byId.path("versionID").asText());
        assertThat(data.path("projectEnvironmentAlias").asText()).isEqualTo("main");
        assertThat(data.path("sessionID").asText()).isNotBlank();
    }

    @Test
    void createSession_errors_401_404_400() throws Exception {
        Map<String, Object> body = Map.of("userID", "u");
        assertThat(post("/v4/sessions/" + projectId + "/environments/main", null, body).status()).isEqualTo(401);
        assertThat(post("/v4/sessions/" + projectId + "/environments/main", "rtk_live_bogus", body).status()).isEqualTo(401);
        // Path project ≠ key project → 404, never another project's data.
        assertThat(post("/v4/sessions/" + projectId + "/environments/main", otherKey, body).status()).isEqualTo(404);
        assertThat(post("/v4/sessions/" + otherProjectId, key, body).status()).isEqualTo(404);
        assertThat(post("/v4/sessions/not-a-uuid", key, body).status()).isEqualTo(404);
        Res unknownEnv = post("/v4/sessions/" + projectId + "/environments/nope", key, body);
        assertThat(unknownEnv.status()).isEqualTo(404);
        assertThat(unknownEnv.body().path("errorCode").asText()).isEqualTo("environment_not_found");
        Res noUser = post("/v4/sessions/" + projectId + "/environments/main", key, Map.of());
        assertThat(noUser.status()).isEqualTo(400);
        assertThat(noUser.body().path("field").asText()).isEqualTo("userID");
        Res badVars = post("/v4/sessions/" + projectId + "/environments/main", key,
                Map.of("userID", "u", "variables", Map.of("tier", "gold")));
        assertThat(badVars.status()).isEqualTo(400);
        assertThat(badVars.body().path("field").asText()).isEqualTo("variables.tier");
    }

    @Test
    void sessionCreate_reservedClockKeys_pinTheConversation_strippedFromState_400Elsewhere() throws Exception {
        JsonNode created = createSession("main", "customer-clock", Map.of("customer_name", "Ada",
                "__clock_override", "2030-01-02T03:04:05Z", "__clock_frozen", true));
        UUID conversationId = UUID.fromString(created.path("transcriptID").asText());
        assertThat(jdbc.queryForObject("SELECT clock_override FROM conversations WHERE id = ?", java.sql.Timestamp.class,
                conversationId).toInstant()).isEqualTo(java.time.Instant.parse("2030-01-02T03:04:05Z"));
        assertThat(jdbc.queryForObject("SELECT clock_frozen FROM conversations WHERE id = ?", Boolean.class, conversationId))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_state WHERE conversation_id = ? AND key LIKE '\\_\\_clock%'",
                Integer.class, conversationId)).isZero();

        // Only session creation may pin the clock: interact variables are 400, before any turn runs.
        int chatsBefore = chatBodies.size();
        Res late = post("/v4/interact", created.path("sessionKey").asText(),
                "{\"action\":{\"type\":\"text\",\"payload\":\"hi\"},\"variables\":{\"__clock_override\":\"2020-01-01T00:00:00Z\"}}");
        assertThat(late.status()).isEqualTo(400);
        assertThat(late.body().path("field").asText()).isEqualTo("variables.__clock_override");
        assertThat(chatBodies).hasSize(chatsBefore);

        // Malformed values are 400 with the key's path, and no conversation is created.
        int conversationsBefore = jdbc.queryForObject("SELECT count(*) FROM conversations", Integer.class);
        Res malformed = post("/v4/sessions/" + projectId + "/environments/main", key,
                Map.of("userID", "customer-clock-2", "variables", Map.of("__clock_frozen", "yes")));
        assertThat(malformed.status()).isEqualTo(400);
        assertThat(malformed.body().path("field").asText()).isEqualTo("variables.__clock_frozen");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations", Integer.class)).isEqualTo(conversationsBefore);

        // An advancing pin (override only).
        JsonNode advancing = createSession("main", "customer-clock-3", Map.of("__clock_override", "2031-06-15T12:00:00Z"));
        UUID advancingId = UUID.fromString(advancing.path("transcriptID").asText());
        assertThat(jdbc.queryForObject("SELECT clock_frozen FROM conversations WHERE id = ?", Boolean.class, advancingId))
                .isFalse();
    }

    @Test
    void trafficSplit_routesDeterministicallyPerUser() throws Exception {
        jdbc.update("INSERT INTO environment_traffic_splits (source_environment_id, target_environment_id, percentage) VALUES (?, ?, 50)",
                mainEnv, stagingEnv);
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            String user = "split-user-" + i;
            UUID first = sessionEnv(createSession(null, user).path("transcriptID").asText());
            UUID second = sessionEnv(createSession(null, user).path("transcriptID").asText());
            assertThat(second).as(user).isEqualTo(first);
            seen.add(first);
        }
        // With a 50% split across 12 users both environments are hit.
        assertThat(seen).containsExactlyInAnyOrder(mainEnv, stagingEnv);
        // The requested (pre-split) environment is recorded.
        assertThat(jdbc.queryForList("SELECT DISTINCT requested_environment_id FROM runtime_sessions WHERE project_id = ?",
                UUID.class, projectId)).containsExactly(mainEnv);
    }

    @Test
    void newSessionForTheSameUser_replacesTheOld() throws Exception {
        JsonNode first = createSession("main", "customer-r");
        JsonNode second = createSession("main", "customer-r");
        assertThat(interact(first.path("sessionKey").asText(), "{\"type\":\"launch\"}").status()).isEqualTo(404);
        assertThat(interact(second.path("sessionKey").asText(), "{\"type\":\"launch\"}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT end_reason FROM runtime_sessions WHERE conversation_id = ?", String.class,
                UUID.fromString(first.path("transcriptID").asText()))).isEqualTo("replaced");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class,
                UUID.fromString(first.path("transcriptID").asText()))).isEqualTo("ENDED");
        // A different user or environment is not replaced.
        JsonNode other = createSession("staging", "customer-r");
        assertThat(interact(second.path("sessionKey").asText(), "{\"type\":\"no-reply\"}").status()).isEqualTo(200);
        assertThat(other.path("sessionKey").asText()).isNotEqualTo(second.path("sessionKey").asText());
        JsonNode ended = hooksOfType("runtime.session.end", 1).get(0).path("data");
        assertThat(ended.path("endReason").asText()).isEqualTo("replaced");
        assertThat(ended.path("transcriptID").asText()).isEqualTo(first.path("transcriptID").asText());
    }

    // ---------------------------------------------------------------------------------------------
    // Interact auth + errors

    @Test
    void interact_401_404_409() throws Exception {
        String sessionKey = createSession("main", "customer-a").path("sessionKey").asText();
        assertThat(interact(null, "{\"type\":\"launch\"}").status()).isEqualTo(401);
        assertThat(interact("garbage", "{\"type\":\"launch\"}").status()).isEqualTo(401);
        Res projectKey = interact(key, "{\"type\":\"launch\"}");
        assertThat(projectKey.status()).isEqualTo(401);
        assertThat(projectKey.body().path("message").asText()).contains("sessionKey");
        assertThat(interact("vf_sess_" + "A".repeat(43), "{\"type\":\"launch\"}").status()).isEqualTo(404);
        assertThat(post("/v4/interact/stream", null, "{\"action\":{\"type\":\"launch\"}}").status()).isEqualTo(401);

        Res launched = interact(sessionKey, "{\"type\":\"launch\"}");
        assertThat(launched.status()).isEqualTo(200);
        assertThat(launched.body().path("traces").isArray()).isTrue();
        Res again = interact(sessionKey, "{\"type\":\"launch\"}");
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.body().path("errorCode").asText()).isEqualTo("session_already_launched");
        assertThat(interact(sessionKey, "{\"type\":\"teleport\"}").status()).isEqualTo(400);
        assertThat(post("/v4/interact", sessionKey, "{}").status()).isEqualTo(400);
        // Browser preflight (chat widgets on another origin) is answered without credentials.
        HttpResponse<String> preflight = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v4/interact"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "https://shop.example.com").header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type").build(), HttpResponse.BodyHandlers.ofString());
        assertThat(preflight.statusCode()).isEqualTo(200);
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin")).contains("https://shop.example.com");
        // Project-key routes reject session keys too.
        assertThat(post("/v4/sessions/" + projectId, sessionKey, Map.of("userID", "x")).status()).isEqualTo(401);
    }

    @Test
    void expiredSession_is404_andTheSweeperEndsItAsTimeout() throws Exception {
        JsonNode created = createSession("main", "customer-e");
        String sessionKey = created.path("sessionKey").asText();
        UUID conversationId = UUID.fromString(created.path("transcriptID").asText());
        jdbc.update("UPDATE runtime_sessions SET expires_at = ? WHERE conversation_id = ?",
                Timestamp.from(Instant.now().minusSeconds(5)), conversationId);
        assertThat(interact(sessionKey, "{\"type\":\"launch\"}").status()).isEqualTo(404);
        assertThat(sessionService.sweepExpired(100)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT end_reason FROM runtime_sessions WHERE conversation_id = ?", String.class,
                conversationId)).isEqualTo("timeout");
        assertThat(hooksOfType("runtime.session.end", 1).get(0).path("data").path("endReason").asText()).isEqualTo("timeout");
        assertThat(conversationEndedHook(conversationId).path("agentId").asText()).isEqualTo(agentId.toString());
        // Sliding expiry: an interact pushes expires_at forward.
        JsonNode fresh = createSession("main", "customer-e2");
        UUID freshConversation = UUID.fromString(fresh.path("transcriptID").asText());
        jdbc.update("UPDATE runtime_sessions SET expires_at = ? WHERE conversation_id = ?",
                Timestamp.from(Instant.now().plusSeconds(30)), freshConversation);
        interact(fresh.path("sessionKey").asText(), "{\"type\":\"launch\"}");
        Timestamp slid = jdbc.queryForObject("SELECT expires_at FROM runtime_sessions WHERE conversation_id = ?",
                Timestamp.class, freshConversation);
        assertThat(slid.toInstant()).isAfter(Instant.now().plusSeconds(25 * 60));
    }

    // ---------------------------------------------------------------------------------------------
    // Actions

    @Test
    void text_nonStreamEnvelope_variablesMerged_andValidated() throws Exception {
        JsonNode created = createSession("main", "customer-t", Map.of("customer_name", "Ada"));
        String sessionKey = created.path("sessionKey").asText();
        UUID conversationId = UUID.fromString(created.path("transcriptID").asText());
        Res res = post("/v4/interact", sessionKey,
                "{\"action\":{\"type\":\"text\",\"payload\":\"hi\"},\"variables\":{\"tier\":3,\"plan\":\"pro\"}}");
        assertThat(res.status()).as(res.raw()).isEqualTo(200);
        assertThat(res.body().fieldNames().next()).isEqualTo("traces");
        assertThat(res.body().path("traces")).hasSize(1);
        assertThat(res.body().path("traces").get(0).path("type").asText()).isEqualTo("text");
        assertThat(res.body().path("traces").get(0).path("payload").path("message").asText()).isEqualTo("Hello there");
        assertThat(chatBodies.get(chatBodies.size() - 1)).contains("Customer: Ada.").contains("hi");
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'tier'",
                String.class, conversationId)).isEqualTo("3");
        // Observed for schema detection with source v4.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM state_shape_observations WHERE environment_id = ? AND key = 'plan' "
                + "AND sources::text LIKE '%v4%'", Integer.class, mainEnv)).isEqualTo(1);

        Res bad = post("/v4/interact", sessionKey, "{\"action\":{\"type\":\"text\",\"payload\":\"hi\"},\"variables\":{\"tier\":\"x\"}}");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.body().path("field").asText()).isEqualTo("variables.tier");
        Res badKey = post("/v4/interact", sessionKey, "{\"action\":{\"type\":\"text\",\"payload\":\"hi\"},\"variables\":{\"bad-key\":1}}");
        assertThat(badKey.body().path("field").asText()).isEqualTo("variables.bad-key");
    }

    @Test
    void everyActionType_mapsToTheDocumentedTurnInput() throws Exception {
        JsonNode created = createSession("main", "customer-x");
        String sessionKey = created.path("sessionKey").asText();
        UUID conversationId = UUID.fromString(created.path("transcriptID").asText());
        assertThat(interact(sessionKey, "{\"type\":\"launch\",\"payload\":{\"plan\":\"gold\"}}").status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'plan'",
                String.class, conversationId)).isEqualTo("\"gold\"");

        Map<String, String> actions = new java.util.LinkedHashMap<>();
        actions.put("{\"type\":\"text\",\"payload\":\"plain text\"}", "plain text");
        actions.put("{\"type\":\"event\",\"payload\":{\"event\":{\"name\":\"cart_abandoned\"},\"label\":\"Cart\"}}", "[event: cart_abandoned] Cart");
        actions.put("{\"type\":\"intent\",\"payload\":{\"query\":\"track my order\",\"intent\":{\"name\":\"track\"},"
                + "\"entities\":[{\"name\":\"order_id\",\"value\":\"A1\"}]}}", "track my order");
        actions.put("{\"type\":\"action\",\"payload\":{\"label\":\"Talk to sales\"}}", "Talk to sales");
        actions.put("{\"type\":\"no-reply\"}", "[user did not reply]");
        actions.put("{\"type\":\"dtmf\",\"payload\":\"42#\"}", "DTMF: 42#");
        for (Map.Entry<String, String> action : actions.entrySet()) {
            Res res = interact(sessionKey, action.getKey());
            assertThat(res.status()).as(action.getKey() + " " + res.raw()).isEqualTo(200);
            assertThat(res.body().path("traces").get(0).path("type").asText()).isEqualTo("text");
            assertThat(chatBodies.get(chatBodies.size() - 1)).as(action.getKey()).contains(action.getValue());
        }
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'entities'",
                String.class, conversationId)).isEqualTo("{\"order_id\": \"A1\"}");
        assertThat(jdbc.queryForList("SELECT metadata->'v4Action'->>'type' FROM conversation_messages WHERE conversation_id = ? "
                + "AND role = 'user' ORDER BY created_at", String.class, conversationId))
                .containsExactly(null, "event", "intent", "action", "no-reply", "dtmf");

        Res handoff = interact(sessionKey, "{\"type\":\"live-agent-handoff\",\"payload\":{\"type\":\"message\",\"message\":\"hi\"}}");
        assertThat(handoff.status()).isEqualTo(400);
        assertThat(handoff.body().path("errorCode").asText()).isEqualTo("handoff_not_configured");

        Res end = interact(sessionKey, "{\"type\":\"end\",\"payload\":{\"reason\":\"customer_left\"}}");
        assertThat(end.status()).isEqualTo(200);
        assertThat(end.body().path("traces")).hasSize(1);
        assertThat(end.body().path("traces").get(0).path("type").asText()).isEqualTo("end");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class, conversationId)).isEqualTo("ENDED");
        assertThat(interact(sessionKey, "{\"type\":\"text\",\"payload\":\"still there?\"}").status()).isEqualTo(404);
        JsonNode endHook = hooksOfType("runtime.session.end", 1).get(0);
        assertThat(endHook.fieldNames()).toIterable().containsExactly("type", "data");
        assertThat(endHook.path("data").path("endReason").asText()).isEqualTo("customer_left");
        assertThat(endHook.path("data").path("transcriptID").asText()).isEqualTo(conversationId.toString());
        assertThat(endHook.path("data").path("environmentID").asText()).isEqualTo(mainEnv.toString());
        assertThat(endHook.path("data").path("projectEnvironmentAlias").asText()).isEqualTo("main");
        assertThat(endHook.path("data").path("versionID").asText()).isEqualTo(created.path("versionID").asText());
        // conversation.ended (platform envelope) names the conversation's root agent, not null.
        JsonNode conversationEnded = conversationEndedHook(conversationId);
        assertThat(conversationEnded.path("agentId").asText()).isEqualTo(agentId.toString());
        assertThat(conversationEnded.path("data").path("endReason").asText()).isEqualTo("customer_left");
    }

    JsonNode conversationEndedHook(UUID conversationId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            for (String body : hookBodies) {
                JsonNode node = json.readTree(body);
                if ("conversation.ended".equals(node.path("event").asText())
                        && conversationId.toString().equals(node.path("conversationId").asText())) {
                    return node;
                }
            }
            assertThat(System.currentTimeMillis()).as("conversation.ended webhook for " + conversationId).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    @Test
    void stream_rawSseFraming() throws Exception {
        String sessionKey = createSession("main", "customer-s").path("sessionKey").asText();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v4/interact/stream"))
                .header("Authorization", sessionKey).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"action\":{\"type\":\"text\",\"payload\":\"SHOW_IMAGE please\"}}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        String raw = r.body();
        String[] frames = raw.split("\n\n");
        List<String> events = new ArrayList<>();
        List<JsonNode> data = new ArrayList<>();
        for (String frame : frames) {
            String[] lines = frame.split("\n");
            assertThat(lines).hasSize(2);
            assertThat(lines[0]).startsWith("event: ");
            assertThat(lines[1]).startsWith("data: ");
            events.add(lines[0].substring(7));
            data.add(json.readTree(lines[1].substring(6)));
        }
        assertThat(events.get(events.size() - 1)).isEqualTo("end");
        assertThat(data.get(data.size() - 1)).isEqualTo(json.readTree("{}"));
        assertThat(events.subList(0, events.size() - 1)).containsOnly("trace");
        List<String> shape = data.subList(0, data.size() - 1).stream()
                .map(d -> d.path("type").asText() + (d.path("type").asText().equals("completion") ? ":" + d.path("payload").path("state").asText() : ""))
                .toList();
        assertThat(shape).containsExactly("completion:start", "completion:content", "completion:content", "completion:end", "text", "visual");
        assertThat(data.get(1).path("payload").path("content").asText()).isEqualTo("Look: ");
        assertThat(data.get(4).path("payload").path("message").asText()).isEqualTo("Look: ![chart](https://img.test/chart.png)");
        assertThat(data.get(5).path("payload").path("visualType").asText()).isEqualTo("image");
        assertThat(data.get(5).path("payload").path("image").asText()).isEqualTo("https://img.test/chart.png");
        assertThat(data.get(5).path("payload").path("canvasVisibility").asText()).isEqualTo("full");
        assertThat(raw).doesNotContain("\"type\":\"end\"");

        // Errors before the stream starts are plain HTTP statuses.
        assertThat(post("/v4/interact/stream", sessionKey, "{\"action\":{\"type\":\"bogus\"}}").status()).isEqualTo(400);
    }

    // ---------------------------------------------------------------------------------------------
    // Attachments

    Res upload(String sessionKey, String path, String filename, String contentType, byte[] content) throws Exception {
        String boundary = "----v4test" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename
                + "\"\r\nContent-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(content);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", sessionKey).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        return new Res(r.statusCode(), r.body().startsWith("{") ? json.readTree(r.body()) : null, r.body(), r.headers());
    }

    static byte[] png() {
        // A real 1x1 PNG.
        return java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
    }

    static byte[] pdf(String text) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(72, 700);
                stream.showText(text);
                stream.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void upload_serve_andFileActionRoundTrip_pdfTextAndVisionImage() throws Exception {
        // A vision-capable model for this agent: images must reach it as image content.
        UUID visionConfig = UUID.randomUUID();
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) "
                        + "SELECT ?, project_id, provider, 'gpt-4o', params, api_key_id FROM model_configs WHERE project_id = ? LIMIT 1",
                visionConfig, projectId);
        jdbc.update("UPDATE agents SET model_config_id = ? WHERE id = ?", visionConfig, agentId);
        JsonNode created = createSession("main", "customer-f");
        String sessionKey = created.path("sessionKey").asText();
        UUID conversationId = UUID.fromString(created.path("transcriptID").asText());

        Res pdfUpload = upload(sessionKey, "/v4/interact/upload", "../in voice.pdf", "application/pdf", pdf("Invoice total 4217 EUR"));
        assertThat(pdfUpload.status()).as(pdfUpload.raw()).isEqualTo(200);
        JsonNode pdfRef = pdfUpload.body();
        assertThat(pdfRef.path("filename").asText()).isEqualTo("in_voice.pdf");
        assertThat(pdfRef.path("mimeType").asText()).isEqualTo("application/pdf");
        assertThat(pdfRef.path("url").asText()).matches("http://app\\.test/v4/files/[0-9A-Za-z]{43}/in_voice\\.pdf");
        assertThat(pdfRef.path("s3Key").asText()).startsWith("sessions/").endsWith("-in_voice.pdf");
        Res imageUpload = upload(sessionKey, "/v4/sessions/upload", "pixel.png", "image/png", png());
        assertThat(imageUpload.status()).as(imageUpload.raw()).isEqualTo(200);

        // Serving: public, correct headers.
        String pdfPath = URI.create(pdfRef.path("url").asText()).getRawPath();
        Res served = get(pdfPath);
        assertThat(served.status()).isEqualTo(200);
        assertThat(served.headers().firstValue("Content-Type").orElse("")).isEqualTo("application/pdf");
        assertThat(served.headers().firstValue("Content-Disposition").orElse("")).startsWith("inline");
        assertThat(served.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(served.raw()).startsWith("%PDF-");
        assertThat(get("/v4/files/" + "B".repeat(43) + "/x.pdf").status()).isEqualTo(404);

        String files = "[" + json.writeValueAsString(pdfRef) + "," + json.writeValueAsString(imageUpload.body()) + "]";
        Res turn = post("/v4/interact?debug=true", sessionKey,
                "{\"action\":{\"type\":\"file\",\"payload\":{\"text\":\"Can you check this invoice?\",\"files\":" + files + "}}}");
        assertThat(turn.status()).as(turn.raw()).isEqualTo(200);
        String modelRequest = chatBodies.get(chatBodies.size() - 1);
        assertThat(modelRequest).contains("Can you check this invoice?").contains("Invoice total 4217 EUR")
                .contains("Attached file: in_voice.pdf");
        assertThat(modelRequest).contains("image_url").contains("data:image/png;base64,");
        // Recorded on the user message (metadata.attachments) and shown on the timeline.
        JsonNode meta = json.readTree(jdbc.queryForObject("SELECT metadata::text FROM conversation_messages WHERE conversation_id = ? "
                + "AND role = 'user' ORDER BY created_at DESC LIMIT 1", String.class, conversationId));
        assertThat(meta.path("attachments")).hasSize(2);
        assertThat(meta.path("attachments").get(0).path("filename").asText()).isEqualTo("in_voice.pdf");
        assertThat(meta.path("attachments").get(1).path("mimeType").asText()).isEqualTo("image/png");
        assertThat(jdbc.queryForObject("SELECT content FROM conversation_messages WHERE conversation_id = ? AND role = 'user' "
                + "ORDER BY created_at DESC LIMIT 1", String.class, conversationId)).isEqualTo("Can you check this invoice?");

        // A follow-up turn still carries the extracted text in the model's history.
        interact(sessionKey, "{\"type\":\"text\",\"payload\":\"and the total?\"}");
        assertThat(chatBodies.get(chatBodies.size() - 1)).contains("Invoice total 4217 EUR");

        // Expiry cleanup: an expired file is deleted from disk and no longer served.
        jdbc.update("UPDATE runtime_files SET expires_at = ? WHERE token = ?", Timestamp.from(Instant.now().minusSeconds(1)),
                pdfPath.split("/")[3]);
        assertThat(fileService.deleteExpired()).isGreaterThanOrEqualTo(1);
        assertThat(get(pdfPath).status()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM runtime_files WHERE token = ?", Integer.class, pdfPath.split("/")[3])).isZero();
    }

    @Test
    void attachments_refusals_privateMetadataOversizeBadMime() throws Exception {
        String sessionKey = createSession("main", "customer-g").path("sessionKey").asText();
        String privateUrl = "{\"type\":\"file\",\"payload\":{\"files\":[{\"url\":\"http://127.0.0.1:" + hooks.getAddress().getPort()
                + "/x.pdf\",\"mimeType\":\"application/pdf\",\"filename\":\"x.pdf\"}]}}";
        Res refusedPrivate = interact(sessionKey, privateUrl);
        assertThat(refusedPrivate.status()).isEqualTo(400);
        assertThat(refusedPrivate.body().path("field").asText()).isEqualTo("action.payload.files[0].url");
        Res refusedMetadata = interact(sessionKey, "{\"type\":\"file\",\"payload\":{\"files\":[{\"url\":\"http://169.254.169.254/latest/meta-data\","
                + "\"mimeType\":\"text/plain\",\"filename\":\"m.txt\"}]}}");
        assertThat(refusedMetadata.status()).isEqualTo(400);
        assertThat(interact(sessionKey, "{\"type\":\"file\",\"payload\":{\"files\":[{\"url\":\"ftp://x/y\",\"mimeType\":\"text/plain\","
                + "\"filename\":\"y\"}]}}").status()).isEqualTo(400);
        Res missingName = interact(sessionKey, "{\"type\":\"file\",\"payload\":{\"files\":[{\"url\":\"https://x.test/y\",\"mimeType\":\"text/plain\"}]}}");
        assertThat(missingName.body().path("field").asText()).isEqualTo("action.payload.files[0].filename");
        StringBuilder eleven = new StringBuilder("[");
        for (int i = 0; i < 11; i++) {
            eleven.append(i == 0 ? "" : ",").append("{\"url\":\"https://x.test/").append(i).append("\",\"mimeType\":\"text/plain\",\"filename\":\"f\"}");
        }
        assertThat(interact(sessionKey, "{\"type\":\"file\",\"payload\":{\"files\":" + eleven + "]}}").status()).isEqualTo(400);
        assertThat(chatBodies).isEmpty();

        // Upload validation.
        Res tooBig = upload(sessionKey, "/v4/interact/upload", "big.txt", "text/plain", "a".repeat(300_001).getBytes(StandardCharsets.UTF_8));
        assertThat(tooBig.status()).isEqualTo(413);
        Res html = upload(sessionKey, "/v4/interact/upload", "x.html", "text/html", "<!doctype html><script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
        assertThat(html.status()).isEqualTo(400);
        Res disguised = upload(sessionKey, "/v4/interact/upload", "x.png", "image/png", "<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8));
        assertThat(disguised.status()).isEqualTo(400);
        Res wrongType = upload(sessionKey, "/v4/interact/upload", "x.pdf", "application/pdf", png());
        assertThat(wrongType.status()).isEqualTo(400);
        assertThat(upload(key, "/v4/interact/upload", "a.txt", "text/plain", "hi".getBytes(StandardCharsets.UTF_8)).status()).isEqualTo(401);
        // A text upload is served as an attachment, never inline.
        Res text = upload(sessionKey, "/v4/interact/upload", "notes.md", "text/markdown", "# Notes".getBytes(StandardCharsets.UTF_8));
        assertThat(text.status()).isEqualTo(200);
        Res served = get(URI.create(text.body().path("url").asText()).getRawPath());
        assertThat(served.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment");
        assertThat(served.headers().firstValue("Content-Type").orElse("")).matches("text/markdown; ?charset=utf-8");
        // A declared mimeType that disagrees with our stored upload is refused.
        JsonNode ref = text.body();
        Res mismatch = interact(sessionKey, "{\"type\":\"file\",\"payload\":{\"files\":[{\"url\":\"" + ref.path("url").asText()
                + "\",\"mimeType\":\"application/pdf\",\"filename\":\"notes.md\"}]}}");
        assertThat(mismatch.status()).isEqualTo(400);
        assertThat(mismatch.body().path("field").asText()).isEqualTo("action.payload.files[0].mimeType");
    }

    @Test
    void nonVisionModel_getsANote_andADebugTrace() throws Exception {
        String sessionKey = createSession("main", "customer-nv").path("sessionKey").asText();
        JsonNode image = upload(sessionKey, "/v4/interact/upload", "pixel.png", "image/png", png()).body();
        Res turn = post("/v4/interact?debug=true", sessionKey,
                "{\"action\":{\"type\":\"file\",\"payload\":{\"files\":[" + json.writeValueAsString(image) + "]}}}");
        assertThat(turn.status()).as(turn.raw()).isEqualTo(200);
        assertThat(turn.body().path("traces").get(0).path("type").asText()).isEqualTo("debug");
        String modelRequest = chatBodies.get(chatBodies.size() - 1);
        assertThat(modelRequest).contains("[image attached: pixel.png").doesNotContain("image_url");
    }
}
