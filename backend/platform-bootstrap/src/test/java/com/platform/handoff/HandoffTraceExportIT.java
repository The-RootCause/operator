package com.platform.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.runtime.HandoffPort;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.proto.trace.v1.Status;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Human handoff → OpenInference spans over real OTLP/HTTP, decoded by an in-process receiver (the
 * {@code OtlpTraceExportIT} pattern). The {@code request_human_handoff} tool's {@code handoff.start}
 * nests under that TOOL span in the turn's trace; relays, inbound events, a V4 action start and the
 * user's return to the AI are their own short {@code CHAIN} traces carrying {@code session.id} and the
 * routing attributes. A secret in a human agent's message is redacted; a failed create is ERROR.
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.handoff.allow-private-targets=true",
        "platform.handoff.retry-initial-delay=PT0.01S",
        "platform.handoff.max-retries=0",
        // See HumanHandoffIT: avoids the MockMvc + SSE + new JDBC session double-INSERT race.
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.session.SessionAutoConfiguration"})
@AutoConfigureMockMvc
class HandoffTraceExportIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String SECRET = "test-fake-handoff-secret-value";
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<byte[]> otlpBodies = new CopyOnWriteArrayList<>();
    static volatile boolean failCreate = false;
    static final HttpServer receiver;
    static final HttpServer handoffService;
    static final HttpServer model;

    static {
        try {
            receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            receiver.setExecutor(Executors.newCachedThreadPool());
            receiver.createContext("/v1/traces", ex -> {
                otlpBodies.add(ex.getRequestBody().readAllBytes());
                respond(ex, 200, "application/x-protobuf", "");
            });
            receiver.start();

            handoffService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            handoffService.setExecutor(Executors.newCachedThreadPool());
            handoffService.createContext("/hs/", ex -> {
                String path = ex.getRequestURI().getPath();
                ex.getRequestBody().readAllBytes();
                if (path.equals("/hs/conversations")) {
                    if (failCreate) {
                        respond(ex, 400, "application/json", "{\"error\":\"bad queue\"}");
                    } else {
                        respond(ex, 201, "application/json",
                                "{\"conversationId\":\"ext-" + UUID.randomUUID() + "\",\"message\":\"Connecting you to Sam…\"}");
                    }
                    return;
                }
                respond(ex, 202, "application/json", "");
            });
            handoffService.start();

            model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            model.setExecutor(Executors.newCachedThreadPool());
            model.createContext("/v1/chat/completions", HandoffTraceExportIT::chat);
            model.start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void exporter(DynamicPropertyRegistry registry) {
        registry.add("platform.observability.exporters[0].name", () -> "it-receiver");
        registry.add("platform.observability.exporters[0].endpoint",
                () -> "http://127.0.0.1:" + receiver.getAddress().getPort() + "/v1/traces");
    }

    @AfterAll
    static void stop() {
        receiver.stop(0);
        handoffService.stop(0);
        model.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesGcmCipher cipher;
    @Autowired OpenTelemetrySdk sdk;
    @Autowired HandoffPort handoffPort;

    PlatformUser owner;
    UUID projectId;
    UUID envId;
    UUID agentId;

    /** Mock model: calls request_human_handoff when offered, then answers. */
    static void chat(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        boolean toolResult = body.replaceAll("\\s", "").contains("\"role\":\"tool\"");
        StringBuilder out = new StringBuilder();
        if (!toolResult && body.contains("request_human_handoff")) {
            String args = JSON.writeValueAsString("{\"reason\":\"User asked for a human\",\"summary\":\"Refund dispute\"}");
            out.append("data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\","
                    + "\"function\":{\"name\":\"request_human_handoff\",\"arguments\":" + args + "}}]},\"finish_reason\":null}]}\n\n");
            out.append("data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n");
        } else {
            String text = toolResult ? "A human agent will join shortly." : "AI answer";
            out.append("data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{\"content\":\"" + text + "\"},\"finish_reason\":null}]}\n\n");
            out.append("data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n");
        }
        out.append("data: [DONE]\n\n");
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(out.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    static void respond(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
        ex.close();
    }

    record Exported(Span span, Map<String, AnyValue> attrs) {
        String name() {
            return span.getName();
        }

        String str(String key) {
            AnyValue v = attrs.get(key);
            return v == null ? null : v.getStringValue();
        }

        String id() {
            return HexFormat.of().formatHex(span.getSpanId().toByteArray());
        }

        String parentId() {
            return HexFormat.of().formatHex(span.getParentSpanId().toByteArray());
        }

        String traceId() {
            return HexFormat.of().formatHex(span.getTraceId().toByteArray());
        }

        boolean root() {
            return span.getParentSpanId().isEmpty();
        }
    }

    static List<Exported> decode() throws IOException {
        List<Exported> spans = new ArrayList<>();
        for (byte[] body : otlpBodies) {
            for (ResourceSpans rs : ExportTraceServiceRequest.parseFrom(body).getResourceSpansList()) {
                for (ScopeSpans ss : rs.getScopeSpansList()) {
                    for (Span s : ss.getSpansList()) {
                        Map<String, AnyValue> attrs = new LinkedHashMap<>();
                        for (KeyValue kv : s.getAttributesList()) {
                            attrs.put(kv.getKey(), kv.getValue());
                        }
                        spans.add(new Exported(s, attrs));
                    }
                }
            }
        }
        return spans;
    }

    List<Exported> awaitSpans(Predicate<List<Exported>> done) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        List<Exported> spans = List.of();
        while (System.currentTimeMillis() < deadline) {
            sdk.getSdkTracerProvider().forceFlush().join(5, TimeUnit.SECONDS);
            spans = decode();
            if (done.test(spans)) {
                return spans;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("spans not exported in time: " + spans.stream().map(Exported::name).toList());
    }

    static List<Exported> forSession(List<Exported> spans, UUID conversationId, String name) {
        return spans.stream().filter(s -> s.name().equals(name) && conversationId.toString().equals(s.str("session.id"))).toList();
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, Object body,
                     int expected) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
        }
        String content = mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return content.isBlank() ? null : JSON.readTree(content);
    }

    @BeforeEach
    void setUp() {
        failCreate = false;
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("ht-owner-" + suffix, "ht-" + suffix + "@acme.test", "Owner", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "ht-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), owner.id(), OrgRole.OWNER);
        projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "ht-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO environment_variables (environment_id, key, value, is_secret) VALUES (?, 'DESK_TOKEN', ?, true)",
                envId, cipher.encryptToBase64(SECRET));
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt("key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + model.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id, "
                + "allow_human_handoff) VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', 'Be helpful.', ?, true)",
                agentId, envId, modelConfigId);
    }

    String createIntegration() throws Exception {
        JsonNode created = perform(post("/api/v1/projects/" + projectId + "/handoff-integrations").with(as(owner)).with(csrf()),
                Map.of("name", "Desk", "baseUrl", "http://127.0.0.1:" + handoffService.getAddress().getPort() + "/hs",
                        "bearerToken", "svc-token", "defaultQueueId", "billing"), 201);
        return created.path("inboundSecret").asText();
    }

    UUID startConversation() throws Exception {
        JsonNode started = perform(post("/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations")
                .with(as(owner)).with(csrf()), Map.of("state", Map.of("user_name", "Ada")), 200);
        return UUID.fromString(started.path("id").asText());
    }

    void nativeTurn(UUID conversationId, String message) throws Exception {
        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream").param("message", message).with(as(owner)))
                .andReturn().getAsyncResult(30_000);
    }

    /** The streamed turn finishes asynchronously; waits for the tool-started handoff's external id. */
    String externalId(UUID conversationId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            List<String> ids = jdbc.queryForList("SELECT external_conversation_id FROM conversation_handoffs WHERE "
                    + "conversation_id = ? AND external_conversation_id IS NOT NULL ORDER BY requested_at DESC LIMIT 1",
                    String.class, conversationId);
            if (!ids.isEmpty()) {
                return ids.get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no handoff for " + conversationId);
    }

    /** Waits until the conversation has {@code count} assistant messages (the streamed turn is done). */
    void awaitAssistantMessages(UUID conversationId, int count) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, conversationId) < count) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("turn did not finish");
            }
            Thread.sleep(50);
        }
    }

    void inbound(String secret, String ext, String id, String type, Map<String, Object> extra) throws Exception {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", id);
        event.put("conversationId", ext);
        event.put("timestamp", Instant.now().toString());
        event.put("type", type);
        event.putAll(extra);
        perform(post("/handoff/webhook/custom").header("Authorization", "Bearer " + secret),
                Map.of("projectId", projectId.toString(), "events", List.of(event)), 200);
    }

    @Test
    void toolStartNestsInTheTurn_relayAndInboundEventsAreTheirOwnSessionTraces_secretsRedacted() throws Exception {
        String secret = createIntegration();
        UUID conversationId = startConversation();

        nativeTurn(conversationId, "get me a human");
        String ext = externalId(conversationId);
        awaitAssistantMessages(conversationId, 1);
        assertThat(ext).startsWith("ext-");
        nativeTurn(conversationId, "my order is 7310");
        Map<String, Object> sam = Map.of("id", "a-7", "name", "Sam");
        inbound(secret, ext, "e1", "agent.joined", Map.of("agent", sam, "message", "Sam joined the chat."));
        inbound(secret, ext, "e2", "message.received", Map.of("agent", sam, "text", "Hi Ada, the desk code is " + SECRET));
        inbound(secret, ext, "e3", "conversation.ended", Map.of("message", "Sam left."));

        List<Exported> spans = awaitSpans(s -> forSession(s, conversationId, "handoff.inbound").size() == 3
                && !forSession(s, conversationId, "handoff.relay").isEmpty()
                && !forSession(s, conversationId, "handoff.start").isEmpty()
                && !forSession(s, conversationId, "agent helper").isEmpty());

        // handoff.start nests under the request_human_handoff TOOL span of the turn's AGENT trace.
        Exported agent = forSession(spans, conversationId, "agent helper").get(0);
        Exported tool = forSession(spans, conversationId, "request_human_handoff").get(0);
        Exported start = forSession(spans, conversationId, "handoff.start").get(0);
        assertThat(agent.root()).isTrue();
        assertThat(tool.parentId()).isEqualTo(agent.id());
        assertThat(start.parentId()).isEqualTo(tool.id());
        assertThat(start.traceId()).isEqualTo(agent.traceId());
        assertThat(start.str("openinference.span.kind")).isEqualTo("CHAIN");
        assertThat(start.str("handoff.status")).isEqualTo("REQUESTED");
        assertThat(start.str("handoff.trigger")).isEqualTo("TOOL");
        assertThat(start.str("handoff.queue_id")).isEqualTo("billing");
        assertThat(start.str("handoff.external_conversation_id")).isEqualTo(ext);
        assertThat(start.str("handoff.id")).isNotBlank();
        assertThat(start.str("input.value")).contains("Refund dispute").contains("User asked for a human");
        assertThat(start.str("output.value")).isEqualTo("Connecting you to Sam…");
        assertThat(start.str("platform.project_id")).isEqualTo(projectId.toString());
        assertThat(start.span().getStatus().getCode()).isEqualTo(Status.StatusCode.STATUS_CODE_OK);

        // The relayed message: its own root CHAIN trace, routed + grouped by session.
        Exported relay = forSession(spans, conversationId, "handoff.relay").get(0);
        assertThat(relay.root()).isTrue();
        assertThat(relay.traceId()).isNotEqualTo(agent.traceId());
        assertThat(relay.str("openinference.span.kind")).isEqualTo("CHAIN");
        assertThat(relay.str("platform.project_id")).isEqualTo(projectId.toString());
        assertThat(relay.str("platform.environment_id")).isEqualTo(envId.toString());
        assertThat(relay.str("user.id")).isEqualTo(owner.id().toString());
        assertThat(relay.str("input.value")).isEqualTo("my order is 7310");
        assertThat(relay.str("handoff.relay.delivered")).isEqualTo("true");
        assertThat(relay.attrs().get("handoff.relay.messages").getIntValue()).isEqualTo(1);
        assertThat(relay.str("handoff.external_conversation_id")).isEqualTo(ext);

        // Inbound events: one root CHAIN trace each, with event type, human agent and content.
        Map<String, Exported> inbound = new LinkedHashMap<>();
        forSession(spans, conversationId, "handoff.inbound").forEach(s -> inbound.put(s.str("handoff.event_type"), s));
        assertThat(inbound).containsOnlyKeys("agent.joined", "message.received", "conversation.ended");
        assertThat(inbound.values()).allMatch(Exported::root).allMatch(s -> "CHAIN".equals(s.str("openinference.span.kind")))
                .allMatch(s -> projectId.toString().equals(s.str("platform.project_id")));
        assertThat(inbound.get("agent.joined").str("handoff.status")).isEqualTo("ACTIVE");
        assertThat(inbound.get("agent.joined").str("handoff.human_agent.name")).isEqualTo("Sam");
        assertThat(inbound.get("agent.joined").str("handoff.event_id")).isEqualTo("e1");
        assertThat(inbound.get("message.received").str("output.value")).isEqualTo("Hi Ada, the desk code is [secret:DESK_TOKEN]");
        assertThat(inbound.get("conversation.ended").str("handoff.status")).isEqualTo("ENDED");
        assertThat(inbound.get("conversation.ended").str("handoff.end_reason")).isEqualTo("agent_ended");

        for (byte[] body : otlpBodies) {
            assertThat(new String(body, StandardCharsets.ISO_8859_1)).doesNotContain(SECRET);
        }
    }

    @Test
    void v4ActionStartAndReturnToAiAreRootTraces_aFailedCreateIsAnError() throws Exception {
        createIntegration();
        UUID conversationId = startConversation();
        HandoffPort.SessionContext ctx = new HandoffPort.SessionContext(projectId, envId, null, "end-user-7", "api", null);
        handoffPort.handleAction(conversationId, "t0", JSON.readTree("{\"reason\":\"asked\"}"), ctx);
        handoffPort.handleAction(conversationId, "t1", JSON.readTree("{\"type\":\"return_to_voiceflow\"}"), ctx);

        UUID failing = startConversation();
        failCreate = true;
        handoffPort.handleAction(failing, "t2", JSON.readTree("{}"), ctx);

        List<Exported> spans = awaitSpans(s -> !forSession(s, conversationId, "handoff.end").isEmpty()
                && !forSession(s, failing, "handoff.start").isEmpty());
        Exported start = forSession(spans, conversationId, "handoff.start").get(0);
        assertThat(start.root()).isTrue();
        assertThat(start.str("handoff.trigger")).isEqualTo("ACTION");
        assertThat(start.str("handoff.status")).isEqualTo("REQUESTED");
        assertThat(start.str("platform.project_id")).isEqualTo(projectId.toString());
        assertThat(start.str("metadata")).contains("\"channel\":\"api\"");

        Exported end = forSession(spans, conversationId, "handoff.end").get(0);
        assertThat(end.root()).isTrue();
        assertThat(end.str("handoff.status")).isEqualTo("ENDED");
        assertThat(end.str("handoff.end_reason")).isEqualTo("return_to_voiceflow");
        assertThat(end.str("handoff.event_type")).isEqualTo("return_to_voiceflow");

        Exported failed = forSession(spans, failing, "handoff.start").get(0);
        assertThat(failed.str("handoff.status")).isEqualTo("FAILED");
        assertThat(failed.span().getStatus().getCode()).isEqualTo(Status.StatusCode.STATUS_CODE_ERROR);
        assertThat(failed.str("http.response.status_code")).isEqualTo("400");
    }
}
