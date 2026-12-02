package com.platform.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.RuntimeApiKeyService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.handoff.HandoffEventPublisher;
import com.platform.application.handoff.HandoffEventPublisher.HandoffLiveEvent;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.runtime.RuntimeSessionService;
import com.sun.net.httpserver.HttpServer;
import io.socket.client.IO;
import io.socket.client.Socket;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The V4 Socket.IO runtime ({@code RuntimeSocketServer}) with a real Socket.IO v4 client
 * ({@code io.socket:socket.io-client} 2.x speaks Engine.IO 4) over WebSocket, real Postgres and a
 * mocked OpenAI-compatible model streaming "Hello" + " there".
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.runtime.session.sweeper-enabled=false",
        "platform.runtime.socket.rate-limit-per-second=5",
        "platform.runtime.socket.max-message-bytes=4096",
        "platform.state.schema-detection.async=false"})
class RuntimeSocketIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final int SOCKET_PORT = freePort();
    static final ObjectMapper JSON = new ObjectMapper();
    static HttpServer provider;

    @DynamicPropertySource
    static void socketPort(DynamicPropertyRegistry registry) {
        registry.add("platform.runtime.socket.port", () -> SOCKET_PORT);
        registry.add("platform.runtime.socket.host", () -> "127.0.0.1");
    }

    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired UserAccountService users;
    @Autowired OrganizationService orgs;
    @Autowired JdbcTemplate jdbc;
    @Autowired RuntimeApiKeyService runtimeApiKeys;
    @Autowired RuntimeSessionService sessionService;
    @Autowired HandoffEventPublisher handoffEvents;
    @Autowired AesGcmCipher cipher;

    UUID projectId;
    UUID mainEnv;
    String key;
    String otherKey;
    final List<Client> clients = new ArrayList<>();

    @BeforeAll
    static void startProvider() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                for (String chunk : List.of("Hello", " there")) {
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + chunk + "\"},\"finish_reason\":null}]}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n").getBytes(StandardCharsets.UTF_8));
                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        provider.start();
    }

    @AfterAll
    static void stopProvider() {
        provider.stop(0);
    }

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var owner = users.createUser("sio-" + suffix, "sio-" + suffix + "@acme.test", "Owner", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "sio-acme-" + suffix, null, owner.id());
        projectId = UUID.randomUUID();
        UUID otherProjectId = UUID.randomUUID();
        mainEnv = UUID.randomUUID();
        UUID agentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "b-" + suffix);
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Other', ?)", otherProjectId, org.id(), "o-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'Production', 'main', true)",
                mainEnv, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt("good-key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + provider.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                + "VALUES (?, ?, 'oracle', 'agents/oracle/agent.yaml', 'Oracle', 'Be brief.', ?)", agentId, mainEnv, modelConfigId);
        jdbc.update("UPDATE environments SET main_agent_id = ? WHERE id = ?", agentId, mainEnv);
        key = runtimeApiKeys.issue(projectId, "rt").plaintextValue();
        otherKey = runtimeApiKeys.issue(otherProjectId, "other").plaintextValue();
    }

    @AfterEach
    void closeClients() {
        clients.forEach(c -> c.socket.close());
        clients.clear();
    }

    // ---------------------------------------------------------------------------------------------
    // Client helper

    record Event(String name, JsonNode data) {
    }

    final class Client {
        final Socket socket;
        final List<Event> events = new CopyOnWriteArrayList<>();

        Client() {
            IO.Options options = new IO.Options();
            options.path = "/v4/interact/socket";
            options.transports = new String[]{"websocket"};
            options.reconnection = false;
            socket = IO.socket(URI.create("http://127.0.0.1:" + SOCKET_PORT), options);
            for (String name : List.of("client.started", "session.created", "action.status", "action.trace",
                    "session.ended", "server.restart", "error")) {
                socket.on(name, args -> events.add(new Event(name, toJson(args))));
            }
            socket.connect();
            clients.add(this);
        }

        JsonNode toJson(Object[] args) {
            try {
                return JSON.readTree(args.length > 0 && args[0] != null ? args[0].toString() : "{}");
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        void emit(String event, Map<String, Object> body) {
            socket.emit(event, new JSONObject(body));
        }

        Event await(String name, Predicate<JsonNode> match) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                for (Event e : events) {
                    if (e.name().equals(name) && match.test(e.data())) {
                        return e;
                    }
                }
                Thread.sleep(20);
            }
            throw new AssertionError("No " + name + " event; got " + events);
        }

        Event await(String name) throws InterruptedException {
            return await(name, d -> true);
        }

        List<Event> traces(String messageId) {
            return events.stream().filter(e -> e.name().equals("action.trace")
                    && messageId.equals(e.data().path("messageID").asText(null))).toList();
        }

        Event start(Object sessionKey, String authorization, String modality, String userId) throws InterruptedException {
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("userID", userId);
            body.put("projectID", projectId.toString());
            body.put("environmentID", "main");
            body.put("sessionKey", sessionKey == null ? JSONObject.NULL : sessionKey);
            if (authorization != null) {
                body.put("authorization", authorization);
            }
            body.put("config", Map.of("modality", modality, "completionEvents", true, "audioEvents", false));
            int before = events.size();
            emit("client.start", body);
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                for (Event e : events.subList(before, events.size())) {
                    if (e.name().equals("client.started") || e.name().equals("error")) {
                        return e;
                    }
                }
                Thread.sleep(20);
            }
            throw new AssertionError("No reply to client.start; got " + events);
        }

        JsonNode createSession() throws InterruptedException {
            emit("session.create", Map.of());
            return await("session.created").data();
        }

        void send(String messageId, String actionJson) {
            try {
                socket.emit("action.send", new JSONObject("{\"messageID\":\"" + messageId + "\",\"action\":" + actionJson + "}"));
            } catch (org.json.JSONException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------

    @Test
    void start_create_text_end_fullFlow() throws Exception {
        Client c = new Client();
        Event started = c.start(null, key, "chat", "user-1");
        assertThat(started.name()).isEqualTo("client.started");
        assertThat(started.data().path("newSessionRequired").asBoolean()).isTrue();
        assertThat(started.data().path("versionID").asText()).startsWith("v_");

        JsonNode created = c.createSession();
        assertThat(created.path("sessionKey").asText()).startsWith("vf_sess_");
        String transcriptId = created.path("transcriptID").asText();
        assertThat(created.path("turnID").asText()).isNotBlank();

        c.send("m1", "{\"type\":\"text\",\"payload\":\"hi\"}");
        assertThat(c.await("action.status", d -> "m1".equals(d.path("messageID").asText())).data().path("status").asText())
                .isEqualTo("accepted");
        c.await("action.trace", d -> "m1".equals(d.path("messageID").asText())
                && "text".equals(d.path("trace").path("type").asText()));
        List<String> types = c.traces("m1").stream()
                .map(e -> e.data().path("trace").path("type").asText() + ":"
                        + (e.data().path("trace").path("payload").has("state")
                        ? e.data().path("trace").path("payload").path("state").asText()
                        : e.data().path("trace").path("payload").path("message").asText()))
                .toList();
        assertThat(types).containsExactly("completion:start", "completion:content", "completion:content", "completion:end", "text:Hello there");
        assertThat(c.traces("m1").get(1).data().path("trace").path("payload").path("content").asText())
                .isEqualTo("Hello");

        c.send("m2", "{\"type\":\"end\",\"payload\":{\"reason\":\"user_left\"}}");
        Event ended = c.await("session.ended");
        assertThat(ended.data().path("reason").asText()).isEqualTo("user_left");
        // The `end` trace goes out before session.ended.
        int endTrace = c.events.indexOf(c.await("action.trace", d -> "m2".equals(d.path("messageID").asText())));
        assertThat(endTrace).isLessThan(c.events.indexOf(ended));
        assertThat(c.traces("m2").get(0).data().path("trace").path("type").asText()).isEqualTo("end");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class,
                UUID.fromString(transcriptId))).isEqualTo("ENDED");

        // After the end the socket has no session.
        c.send("m3", "{\"type\":\"text\",\"payload\":\"again\"}");
        Event rejected = c.await("action.status", d -> "m3".equals(d.path("messageID").asText()));
        assertThat(rejected.data().path("status").asText()).isEqualTo("rejected");
        assertThat(rejected.data().path("reason").asText()).isEqualTo("session_required");
    }

    @Test
    void completionEventsOff_onlyTextTraces_andErrorsAreRejected() throws Exception {
        Client c = new Client();
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("userID", "user-q");
        body.put("projectID", projectId.toString());
        body.put("environmentID", mainEnv.toString());
        body.put("authorization", key);
        body.put("config", Map.of("modality", "api"));
        c.emit("client.start", body);
        c.await("client.started");
        c.createSession();
        c.send("t1", "{\"type\":\"text\",\"payload\":\"hi\"}");
        c.await("action.trace", d -> "t1".equals(d.path("messageID").asText()));
        Thread.sleep(300);
        assertThat(c.traces("t1")).extracting(e -> e.data().path("trace").path("type").asText()).containsExactly("text");

        c.send("t2", "{\"type\":\"launch\"}");
        c.await("action.status", d -> "t2".equals(d.path("messageID").asText()) && "accepted".equals(d.path("status").asText()));
        c.send("t3", "{\"type\":\"launch\"}");
        Event again = c.await("action.status", d -> "t3".equals(d.path("messageID").asText()));
        assertThat(again.data().path("reason").asText()).isEqualTo("session_already_launched");
        c.send("t4", "{\"type\":\"live-agent-handoff\"}");
        assertThat(c.await("action.status", d -> "t4".equals(d.path("messageID").asText())).data().path("reason").asText())
                .isEqualTo("handoff_not_configured");
    }

    @Test
    void sessionCreate_reservedClockKeys_pinTheConversation() throws Exception {
        Client c = new Client();
        c.start(null, key, "chat", "user-clock");
        c.emit("session.create", Map.of("variables",
                Map.of("__clock_override", "2030-01-02T03:04:05Z", "__clock_frozen", true)));
        String transcriptId = c.await("session.created").data().path("transcriptID").asText();
        UUID conversationId = UUID.fromString(transcriptId);
        assertThat(jdbc.queryForObject("SELECT clock_frozen FROM conversations WHERE id = ?", Boolean.class, conversationId))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT clock_override FROM conversations WHERE id = ?", java.sql.Timestamp.class,
                conversationId).toInstant()).isEqualTo(java.time.Instant.parse("2030-01-02T03:04:05Z"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_state WHERE conversation_id = ? AND key LIKE '\\_\\_clock%'",
                Integer.class, conversationId)).isZero();

        // action.send variables may not pin the clock afterwards.
        c.socket.emit("action.send", new JSONObject("{\"messageID\":\"k1\",\"action\":{\"type\":\"text\",\"payload\":\"hi\"},"
                + "\"variables\":{\"__clock_override\":\"2020-01-01T00:00:00Z\"}}"));
        Event status = c.await("action.status", d -> "k1".equals(d.path("messageID").asText()));
        assertThat(status.data().path("status").asText()).isEqualTo("rejected");
        assertThat(status.data().path("reason").asText()).isEqualTo("BAD_REQUEST");
        assertThat(status.data().path("message").asText()).contains("__clock_override").contains("reserved");
    }

    @Test
    void resume_withValidSessionKey_noNewSessionRequired() throws Exception {
        Client first = new Client();
        first.start(null, key, "chat", "user-r");
        String sessionKey = first.createSession().path("sessionKey").asText();
        first.socket.close();

        Client second = new Client();
        Event resumed = second.start(sessionKey, null, "chat", "user-r");
        assertThat(resumed.data().path("newSessionRequired").asBoolean()).isFalse();
        assertThat(resumed.data().path("versionID").asText()).startsWith("v_");
        second.send("r1", "{\"type\":\"text\",\"payload\":\"hi\"}");
        second.await("action.trace", d -> "r1".equals(d.path("messageID").asText())
                && "text".equals(d.path("trace").path("type").asText()));

        // Another user, or a junk key → a new session is required (never another user's session).
        Client other = new Client();
        assertThat(other.start(sessionKey, null, "chat", "someone-else").data().path("newSessionRequired").asBoolean()).isTrue();
        Client junk = new Client();
        Event junkStart = junk.start("vf_sess_doesnotexist", null, "chat", "user-r");
        assertThat(junkStart.data().path("newSessionRequired").asBoolean()).isTrue();
        // Without authorization a new session cannot be created.
        junk.emit("session.create", Map.of());
        assertThat(junk.await("error").data().path("code").asText()).isEqualTo("unauthorized");
    }

    @Test
    void badKey_and_voiceModality_areErrors() throws Exception {
        Client c = new Client();
        Event bad = c.start(null, "rtk_live_bogus", "chat", "u");
        assertThat(bad.name()).isEqualTo("error");
        assertThat(bad.data().path("code").asText()).isEqualTo("unauthorized");
        Event otherProject = c.start(null, otherKey, "chat", "u");
        assertThat(otherProject.data().path("code").asText()).isEqualTo("unauthorized");

        Event voice = c.start(null, key, "voice", "u");
        assertThat(voice.name()).isEqualTo("error");
        assertThat(voice.data().path("code").asText()).isEqualTo("modality_not_supported");

        c.send("x", "{\"type\":\"text\",\"payload\":\"hi\"}");
        assertThat(c.await("action.status", d -> "x".equals(d.path("messageID").asText())).data().path("reason").asText())
                .isEqualTo("session_required");
    }

    @Test
    void handoffPush_reachesTheSocketAsActionTrace() throws Exception {
        Client c = new Client();
        c.start(null, key, "chat", "user-h");
        UUID conversationId = UUID.fromString(c.createSession().path("transcriptID").asText());
        Map<String, Object> trace = Map.of("type", "text", "payload",
                Map.of("message", "Hi, I'm Sam from support", "ai", false, "humanAgent", Map.of("name", "Sam")));
        handoffEvents.publish(new HandoffLiveEvent(conversationId, "message", List.of(trace), Map.of(), Instant.now()));
        Event pushed = c.await("action.trace", d -> d.path("messageID").isNull());
        assertThat(pushed.data().path("trace").path("payload").path("message").asText())
                .isEqualTo("Hi, I'm Sam from support");
    }

    @Test
    void rateLimit_andMessageSizeCap() throws Exception {
        Client c = new Client();
        c.start(null, key, "chat", "user-l");
        c.createSession();
        for (int i = 0; i < 12; i++) {
            c.send("rl" + i, "{\"type\":\"no-such-action\"}");
        }
        c.await("action.status", d -> "rate_limited".equals(d.path("reason").asText()));
        Thread.sleep(500);
        long limited = c.events.stream().filter(e -> "rate_limited".equals(e.data().path("reason").asText())).count();
        assertThat(limited).isBetween(1L, 7L);

        Thread.sleep(1100); // refill
        c.send("big", "{\"type\":\"text\",\"payload\":\"" + "x".repeat(5000) + "\"}");
        assertThat(c.await("action.status", d -> "big".equals(d.path("messageID").asText())).data().path("reason").asText())
                .isEqualTo("message_too_large");
    }

    @Test
    void sessionEnded_onReplace_andTimeout() throws Exception {
        Client c = new Client();
        c.start(null, key, "chat", "user-e");
        String transcript = c.createSession().path("transcriptID").asText();
        // A new session for the same user + environment (here: another socket) replaces this one.
        Client c2 = new Client();
        c2.start(null, key, "chat", "user-e");
        String transcript2 = c2.createSession().path("transcriptID").asText();
        assertThat(c.await("session.ended").data().path("reason").asText()).isEqualTo("replaced");
        assertThat(transcript2).isNotEqualTo(transcript);

        jdbc.update("UPDATE runtime_sessions SET expires_at = ? WHERE conversation_id = ?",
                Timestamp.from(Instant.now().minusSeconds(5)), UUID.fromString(transcript2));
        assertThat(sessionService.sweepExpired(100)).isGreaterThanOrEqualTo(1);
        assertThat(c2.await("session.ended").data().path("reason").asText()).isEqualTo("timeout");
        // The replaced socket never saw the other one's end.
        assertThat(c.events.stream().filter(e -> e.name().equals("session.ended")).count()).isEqualTo(1);
    }
}
