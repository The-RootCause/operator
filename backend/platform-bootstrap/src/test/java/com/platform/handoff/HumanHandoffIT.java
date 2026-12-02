package com.platform.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.handoff.HandoffEventPublisher;
import com.platform.application.handoff.HandoffInboundWebhookService;
import com.platform.application.handoff.HandoffOutboundDispatcher;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.application.runtime.HandoffPort;
import com.platform.application.runtime.RuntimeFileRef;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Voiceflow-compatible custom human handoff end to end: real Postgres, a mock handoff service, a mock
 * OpenAI-compatible model and a webhook receiver (all JDK {@code HttpServer}s on loopback, hence the
 * private-target opt-ins). Covers integration CRUD/secrets/SSRF/test call, starting via the
 * {@code live-agent-handoff} action and via the {@code request_human_handoff} tool, relay (text +
 * files, idempotency keys), inbound events (auth, HMAC, dedupe, project mismatch, file.received
 * validation), status transitions, the AI pause and resume, retries and platform webhooks.
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.public-base-url=http://app.test",
        "platform.handoff.allow-private-targets=true",
        "platform.handoff.retry-initial-delay=PT0.01S",
        "platform.webhooks.allow-private-targets=true",
        // MockMvc SSE requests start a brand-new JDBC session each time; the request thread and the
        // async response thread can both INSERT it (intermittent spring_session_pk
        // DuplicateKeyException). Sessions aren't under test here, so keep them in memory.
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.session.SessionAutoConfiguration"})
@AutoConfigureMockMvc
class HumanHandoffIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    record Received(String method, String path, Map<String, String> headers, JsonNode body) {
    }

    static final ObjectMapper JSON = new ObjectMapper();
    static HttpServer handoffService;
    static HttpServer model;
    static HttpServer hooks;
    static final List<Received> handoffCalls = new CopyOnWriteArrayList<>();
    static final List<String> chatBodies = new CopyOnWriteArrayList<>();
    static final List<String> hookEvents = new CopyOnWriteArrayList<>();
    static final AtomicInteger createFailures = new AtomicInteger();
    static volatile int createFailureStatus = 503;
    static volatile boolean modelCallsTool = false;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.platform.application.crypto.AesGcmCipher cipher;
    @Autowired HandoffPort handoffPort;
    @Autowired HandoffEventPublisher publisher;

    PlatformUser owner;
    PlatformUser member;
    UUID projectId;
    UUID otherProjectId;
    UUID envId;
    UUID agentId;

    @BeforeAll
    static void startServers() throws IOException {
        handoffService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        handoffService.setExecutor(Executors.newCachedThreadPool());
        handoffService.createContext("/hs/", ex -> {
            String path = ex.getRequestURI().getPath();
            byte[] raw = ex.getRequestBody().readAllBytes();
            JsonNode body = raw.length == 0 ? null : JSON.readTree(raw);
            handoffCalls.add(new Received(ex.getRequestMethod(), path, Map.of(
                    "authorization", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")),
                    "idempotency", String.valueOf(ex.getRequestHeaders().getFirst("X-Voiceflow-Idempotency-Key"))), body));
            if (path.equals("/hs/conversations")) {
                if (createFailures.getAndDecrement() > 0) {
                    respond(ex, createFailureStatus, "{\"error\":{\"code\":\"unavailable\"}}");
                    return;
                }
                respond(ex, 201, "{\"conversationId\":\"ext-" + UUID.randomUUID() + "\",\"message\":\"Connecting you to Sam…\"}");
                return;
            }
            respond(ex, 202, "");
        });
        handoffService.start();

        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.setExecutor(Executors.newCachedThreadPool());
        model.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            chatBodies.add(body);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            boolean toolResultPresent = body.replaceAll("\\s", "").contains("\"role\":\"tool\"");
            try (OutputStream out = ex.getResponseBody()) {
                if (modelCallsTool && !toolResultPresent && body.contains("request_human_handoff")) {
                    String args = JSON.writeValueAsString("{\"reason\":\"User asked for a human\",\"summary\":\"Refund dispute\"}");
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,"
                            + "\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"request_human_handoff\","
                            + "\"arguments\":" + args + "}}]},\"finish_reason\":null}]}\n\n").getBytes(StandardCharsets.UTF_8));
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n").getBytes(StandardCharsets.UTF_8));
                } else {
                    String text = toolResultPresent ? "A human agent will join shortly." : "AI answer";
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + text + "\"},\"finish_reason\":null}]}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                            + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n").getBytes(StandardCharsets.UTF_8));
                }
                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        model.start();

        hooks = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hooks.setExecutor(Executors.newCachedThreadPool());
        hooks.createContext("/hooks", ex -> {
            ex.getRequestBody().readAllBytes();
            hookEvents.add(ex.getRequestHeaders().getFirst("X-Webhook-Event"));
            respond(ex, 200, "");
        });
        hooks.start();
    }

    static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
        ex.close();
    }

    @AfterAll
    static void stopServers() {
        handoffService.stop(0);
        model.stop(0);
        hooks.stop(0);
    }

    @BeforeEach
    void setUp() {
        handoffCalls.clear();
        chatBodies.clear();
        hookEvents.clear();
        createFailures.set(0);
        createFailureStatus = 503;
        modelCallsTool = false;
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("ho-owner-" + suffix, "ho-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("ho-member-" + suffix, "ho-member-" + suffix + "@acme.test", "Member", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "ho-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        projectId = UUID.randomUUID();
        otherProjectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Other', ?)", otherProjectId, org.id(), "other-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt("key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + model.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                + "VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', 'Be helpful.', ?)", agentId, envId, modelConfigId);
    }

    // ---------------------------------------------------------------------------------------------

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode perform(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : objectMapper.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + handoffService.getAddress().getPort() + "/hs";
    }

    String integrationsPath() {
        return "/api/v1/projects/" + projectId + "/handoff-integrations";
    }

    /** Creates the project's integration; returns the inbound secret. */
    String createIntegration() throws Exception {
        JsonNode created = perform(post(integrationsPath()).with(as(owner)).with(csrf()),
                Map.of("name", "Desk", "baseUrl", baseUrl(), "bearerToken", "svc-token", "defaultQueueId", "billing"), 201);
        return created.path("inboundSecret").asText();
    }

    UUID startConversation() throws Exception {
        JsonNode started = perform(post("/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations")
                .with(as(member)).with(csrf()), "{\"state\":{\"user_name\":\"Ada\",\"email\":\"ada@x.test\"}}", 200);
        return UUID.fromString(started.path("id").asText());
    }

    String externalId(UUID conversationId) {
        return jdbc.queryForObject("SELECT external_conversation_id FROM conversation_handoffs WHERE conversation_id = ? "
                + "ORDER BY requested_at DESC LIMIT 1", String.class, conversationId);
    }

    String handoffStatus(UUID conversationId) {
        return jdbc.queryForObject("SELECT status FROM conversation_handoffs WHERE conversation_id = ? "
                + "ORDER BY requested_at DESC LIMIT 1", String.class, conversationId);
    }

    String conversationStatus(UUID conversationId) {
        return jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class, conversationId);
    }

    JsonNode inbound(String auth, UUID project, int expected, Map<String, Object>... events) throws Exception {
        MockHttpServletRequestBuilder request = post("/handoff/webhook/custom");
        if (auth != null) {
            request.header("Authorization", auth);
        }
        return perform(request, Map.of("projectId", project.toString(), "events", List.of(events)), expected);
    }

    static Map<String, Object> event(String id, String conversationId, String type, Map<String, Object> extra) {
        Map<String, Object> event = new java.util.LinkedHashMap<>();
        event.put("id", id);
        event.put("conversationId", conversationId);
        event.put("timestamp", Instant.now().toString());
        event.put("type", type);
        event.putAll(extra);
        return event;
    }

    static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            Thread.sleep(50);
        }
    }

    void nativeTurn(UUID conversationId, String message) throws Exception {
        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream").param("message", message).with(as(member)))
                .andExpect(request().asyncStarted());
    }

    // ---------------------------------------------------------------------------------------------

    @Test
    void integrationCrud_secretsNeverReturned_adminWrites_ssrf_test() throws Exception {
        assertThat(handoffPort).isInstanceOf(HumanHandoffService.class);
        perform(post(integrationsPath()).with(as(member)).with(csrf()), Map.of("name", "x", "baseUrl", baseUrl()), 403);
        JsonNode metadata = perform(post(integrationsPath()).with(as(owner)).with(csrf()),
                Map.of("name", "x", "baseUrl", "http://169.254.169.254/latest"), 400);
        assertThat(metadata.path("field").asText()).isEqualTo("baseUrl");

        JsonNode created = perform(post(integrationsPath()).with(as(owner)).with(csrf()),
                Map.of("name", "Desk", "baseUrl", baseUrl(), "bearerToken", "svc-token"), 201);
        String secret = created.path("inboundSecret").asText();
        assertThat(secret).startsWith("hsk_").hasSizeGreaterThan(32);
        assertThat(created.path("integration").path("bearerTokenSet").asBoolean()).isTrue();
        assertThat(created.path("integration").path("webhookUrl").asText()).isEqualTo("http://app.test/handoff/webhook/custom");
        String id = created.path("integration").path("id").asText();

        JsonNode list = perform(get(integrationsPath()).with(as(member)), null, 200);
        assertThat(list).hasSize(1);
        assertThat(list.toString()).doesNotContain("svc-token").doesNotContain(secret);
        assertThat(jdbc.queryForObject("SELECT bearer_token_encrypted FROM handoff_integrations WHERE id = ?::uuid",
                String.class, id)).doesNotContain("svc-token");

        JsonNode second = perform(post(integrationsPath()).with(as(owner)).with(csrf()),
                Map.of("name", "Second", "baseUrl", baseUrl()), 400);
        assertThat(second.path("field").asText()).isEqualTo("enabled");

        JsonNode rotated = perform(post(integrationsPath() + "/" + id + "/rotate-secret").with(as(owner)).with(csrf()), null, 200);
        assertThat(rotated.path("inboundSecret").asText()).startsWith("hsk_").isNotEqualTo(secret);

        JsonNode updated = perform(put(integrationsPath() + "/" + id).with(as(owner)).with(csrf()),
                Map.of("defaultQueueId", "vip", "bearerToken", ""), 200);
        assertThat(updated.path("defaultQueueId").asText()).isEqualTo("vip");
        assertThat(updated.path("bearerTokenSet").asBoolean()).isFalse();

        JsonNode test = perform(post(integrationsPath() + "/" + id + "/test").with(as(owner)).with(csrf()), null, 200);
        assertThat(test.path("ok").asBoolean()).isTrue();
        assertThat(handoffCalls).extracting(Received::path).containsExactly("/hs/conversations",
                "/hs/conversations/" + test.path("conversationId").asText() + "/end");
        assertThat(handoffCalls.get(0).body().path("metadata").path("test").asBoolean()).isTrue();
        perform(post(integrationsPath() + "/" + id + "/test").with(as(member)).with(csrf()), null, 403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action LIKE 'handoff_integration.%' AND project_id = ?",
                Integer.class, projectId)).isEqualTo(3);
    }

    @Test
    void actionTrigger_relay_inbound_dedupe_pause_resume_webhooks() throws Exception {
        String secret = createIntegration();
        perform(post("/api/v1/environments/" + envId + "/webhooks").with(as(owner)).with(csrf()),
                Map.of("url", "http://127.0.0.1:" + hooks.getAddress().getPort() + "/hooks",
                        "eventTypes", List.of("conversation.handoff.requested", "conversation.handoff.started",
                                "conversation.handoff.ended")), 201);
        UUID conversationId = startConversation();
        nativeTurn(conversationId, "I want a refund");
        await(() -> chatBodies.size() == 1 && jdbc.queryForObject(
                "SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, conversationId) == 1);

        List<HandoffEventPublisher.HandoffLiveEvent> live = new CopyOnWriteArrayList<>();
        try (var subscription = publisher.subscribe(conversationId, live::add)) {
            HandoffPort.SessionContext ctx = new HandoffPort.SessionContext(projectId, envId, null, "end-user-7", "api", null);
            List<Map<String, Object>> traces = handoffPort.handleAction(conversationId, "t0", JSON.readTree("{}"), ctx);
            assertThat(traces).hasSize(1);
            assertThat(traces.get(0).get("type")).isEqualTo("text");
            assertThat(((Map<?, ?>) traces.get(0).get("payload")).get("message")).isEqualTo("Connecting you to Sam…");

            Received create = handoffCalls.get(0);
            assertThat(create.path()).isEqualTo("/hs/conversations");
            assertThat(create.headers().get("authorization")).isEqualTo("Bearer svc-token");
            assertThat(create.headers().get("idempotency")).hasSize(64);
            JsonNode body = create.body();
            assertThat(body.path("endUser").path("externalId").asText()).isEqualTo("end-user-7");
            assertThat(body.path("endUser").path("name").asText()).isEqualTo("Ada");
            assertThat(body.path("endUser").path("email").asText()).isEqualTo("ada@x.test");
            assertThat(body.path("endUser").path("locale").asText()).isEqualTo("en");
            assertThat(body.path("queueId").asText()).isEqualTo("billing");
            assertThat(body.path("context").path("type").asText()).isEqualTo("custom");
            assertThat(body.path("context").path("summary").asText()).contains("I want a refund");
            assertThat(body.path("context").path("transcript")).hasSize(2);
            assertThat(body.path("context").path("transcript").get(0).path("role").asText()).isEqualTo("user");
            assertThat(body.path("context").path("transcript").get(1).path("content").asText()).isEqualTo("AI answer");
            assertThat(body.path("voiceflow").path("transcriptId").asText()).isEqualTo(conversationId.toString());
            assertThat(body.path("voiceflow").path("projectId").asText()).isEqualTo(projectId.toString());
            assertThat(body.path("voiceflow").path("channel").asText()).isEqualTo("api");

            assertThat(handoffStatus(conversationId)).isEqualTo("REQUESTED");
            assertThat(conversationStatus(conversationId)).isEqualTo("HANDED_OVER");
            assertThat(handoffPort.isHandedOver(conversationId)).isTrue();
            String ext = externalId(conversationId);

            // Relay: text + two files; a retried turn reuses the same idempotency keys.
            handoffCalls.clear();
            List<RuntimeFileRef> files = List.of(
                    new RuntimeFileRef("https://files.test/a.png", "image/png", "a.png", 10L, null),
                    new RuntimeFileRef("https://files.test/b.pdf", "application/pdf", "b.pdf", 20L, null));
            assertThat(handoffPort.relayUserInput(conversationId, "turn-1", "here are files", files, ctx)).isEmpty();
            assertThat(handoffCalls).hasSize(3).allSatisfy(r ->
                    assertThat(r.path()).isEqualTo("/hs/conversations/" + ext + "/messages"));
            assertThat(handoffCalls.get(0).body().path("type").asText()).isEqualTo("text");
            assertThat(handoffCalls.get(0).body().path("text").asText()).isEqualTo("here are files");
            assertThat(handoffCalls.get(0).body().path("id").asText()).startsWith("vf_");
            assertThat(handoffCalls.get(1).body().path("type").asText()).isEqualTo("file");
            assertThat(handoffCalls.get(1).body().path("file").path("url").asText()).isEqualTo("https://files.test/a.png");
            assertThat(handoffCalls.get(1).body().path("file").path("name").asText()).isEqualTo("a.png");
            assertThat(handoffCalls.get(2).body().path("file").path("contentType").asText()).isEqualTo("application/pdf");
            List<String> firstKeys = handoffCalls.stream().map(r -> r.headers().get("idempotency")).toList();
            assertThat(firstKeys).doesNotHaveDuplicates();
            assertThat(firstKeys.get(0)).isEqualTo(HandoffOutboundDispatcher.idempotencyKey(conversationId, "message", "turn-1", "text"));
            handoffCalls.clear();
            handoffPort.relayUserInput(conversationId, "turn-1", "here are files", files, ctx);
            assertThat(handoffCalls.stream().map(r -> r.headers().get("idempotency")).toList()).isEqualTo(firstKeys);
            assertThat(jdbc.queryForObject("SELECT metadata->'attachments'->1->>'filename' FROM conversation_messages "
                    + "WHERE conversation_id = ? AND content = 'here are files' LIMIT 1", String.class, conversationId))
                    .isEqualTo("b.pdf");

            // live-agent-handoff file_upload action.
            handoffCalls.clear();
            handoffPort.handleAction(conversationId, "t2", JSON.readTree(
                    "{\"type\":\"file_upload\",\"files\":[{\"url\":\"https://files.test/c.txt\",\"filename\":\"c.txt\","
                            + "\"mimeType\":\"text/plain\",\"size\":3}]}"), ctx);
            assertThat(handoffCalls).singleElement().satisfies(r ->
                    assertThat(r.body().path("file").path("name").asText()).isEqualTo("c.txt"));

            // Inbound: auth and project matching.
            Map<String, Object> joined = event("e1", ext, "agent.joined",
                    Map.of("agent", Map.of("id", "a-1", "name", "Sam", "avatarUrl", "https://img.test/sam.png")));
            inbound(null, projectId, 401, joined);
            inbound("Bearer wrong", projectId, 401, joined);
            inbound("Bearer " + secret, otherProjectId, 404, joined);
            inbound("Bearer " + secret, UUID.randomUUID(), 404, joined);
            inbound("Bearer " + secret, projectId, 404, event("e0", "ext-unknown", "agent.joined", Map.of("agent", Map.of("name", "Sam"))));
            JsonNode ok = inbound("Bearer " + secret, projectId, 200, joined);
            assertThat(ok.path("success").asBoolean()).isTrue();
            assertThat(handoffStatus(conversationId)).isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT agent_name FROM conversation_handoffs WHERE conversation_id = ?",
                    String.class, conversationId)).isEqualTo("Sam");
            JsonNode dup = inbound("Bearer " + secret, projectId, 200, joined);
            assertThat(dup.path("duplicates").asInt()).isEqualTo(1);

            // message.received via the Voiceflow HMAC signature scheme.
            String raw = JSON.writeValueAsString(Map.of("projectId", projectId.toString(), "events",
                    List.of(event("e2", ext, "message.received", Map.of("agent", Map.of("name", "Sam"), "text", "Hi Ada, I'm Sam.")))));
            String ts = String.valueOf(Instant.now().getEpochSecond());
            mvc.perform(post("/handoff/webhook/custom").contentType(MediaType.APPLICATION_JSON).content(raw)
                            .header("X-Signature-Timestamp", ts)
                            .header("X-Signature", "primary=" + HandoffInboundWebhookService.hmacBase64(secret, ts + raw)))
                    .andExpect(status().isOk());
            assertThat(jdbc.queryForObject("SELECT metadata->'humanAgent'->>'name' FROM conversation_messages "
                    + "WHERE conversation_id = ? AND role = 'human_agent'", String.class, conversationId)).isEqualTo("Sam");

            // file.received: url required; image → visual trace; pdf → text trace with a file link.
            JsonNode missingUrl = inbound("Bearer " + secret, projectId, 400,
                    event("e3", ext, "file.received", Map.of("agent", Map.of("name", "Sam"), "file", Map.of("name", "x.png"))));
            assertThat(missingUrl.toString()).contains("file.url is required");
            inbound("Bearer " + secret, projectId, 200,
                    event("e4", ext, "file.received", Map.of("agent", Map.of("name", "Sam"),
                            "file", Map.of("url", "https://cdn.test/receipt.png", "name", "receipt.png", "contentType", "image/png", "size", 1200))),
                    event("e5", ext, "file.received", Map.of("agent", Map.of("name", "Sam"),
                            "file", Map.of("url", "https://cdn.test/terms.pdf", "name", "terms.pdf", "contentType", "application/pdf"))));
            assertThat(jdbc.queryForList("SELECT metadata->'attachments'->0->>'filename' FROM conversation_messages "
                            + "WHERE conversation_id = ? AND role = 'human_agent' AND metadata->'attachments' IS NOT NULL ORDER BY created_at",
                    String.class, conversationId)).containsExactly("receipt.png", "terms.pdf");
            assertThat(live).extracting(HandoffEventPublisher.HandoffLiveEvent::kind)
                    .containsSubsequence("requested", "started", "message", "file", "file");
            List<HandoffEventPublisher.HandoffLiveEvent> fileEvents = live.stream().filter(e -> e.kind().equals("file")).toList();
            assertThat(fileEvents.get(0).traces().get(0).get("type")).isEqualTo("visual");
            assertThat(fileEvents.get(1).traces().get(0).get("type")).isEqualTo("text");
            assertThat(((Map<?, ?>) fileEvents.get(1).traces().get(0).get("payload")).get("file")).isNotNull();

            // AI paused while ACTIVE: a native chat turn is relayed, the model is not called.
            handoffCalls.clear();
            nativeTurn(conversationId, "are you a bot?");
            await(() -> handoffCalls.stream().anyMatch(r -> "are you a bot?".equals(r.body().path("text").asText())));
            Thread.sleep(300);
            assertThat(chatBodies).hasSize(1);

            // conversation.ended → ENDED, AI resumes.
            inbound("Bearer " + secret, projectId, 200, event("e6", ext, "conversation.ended", Map.of("message", "Sam left the chat.")));
            assertThat(handoffStatus(conversationId)).isEqualTo("ENDED");
            assertThat(conversationStatus(conversationId)).isEqualTo("ACTIVE");
            assertThat(handoffPort.isHandedOver(conversationId)).isFalse();
            assertThat(live.get(live.size() - 1).kind()).isEqualTo("ended");
            // An event for the ended conversation is now unknown (404) unless it's a duplicate.
            inbound("Bearer " + secret, projectId, 200, event("e6", ext, "conversation.ended", Map.of()));
            inbound("Bearer " + secret, projectId, 404, event("e7", ext, "message.received",
                    Map.of("agent", Map.of("name", "Sam"), "text", "late")));
            nativeTurn(conversationId, "thanks");
            await(() -> chatBodies.size() == 2);
            assertThat(chatBodies.get(1)).contains("Hi Ada, I'm Sam.");
        }

        // Timeline markers + human_agent messages.
        JsonNode timeline = perform(get("/api/v1/conversations/" + conversationId + "/timeline").with(as(member)), null, 200);
        List<String> kinds = new java.util.ArrayList<>();
        timeline.path("events").forEach(e -> {
            if (e.path("type").asText().equals("handoff")) {
                kinds.add(e.path("kind").asText());
            }
        });
        assertThat(kinds).containsSubsequence("requested", "started", "ended");
        JsonNode state = perform(get("/api/v1/conversations/" + conversationId + "/handoff").with(as(member)), null, 200);
        assertThat(state.path("handedOver").asBoolean()).isFalse();
        assertThat(state.path("current").path("status").asText()).isEqualTo("ENDED");

        await(() -> hookEvents.containsAll(List.of("conversation.handoff.requested", "conversation.handoff.started",
                "conversation.handoff.ended")));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action LIKE 'conversation.handoff.%' "
                + "AND entity_id = ?", Integer.class, conversationId)).isEqualTo(2);
    }

    @Test
    void toolTrigger_onlyWhenTheAgentAllowsIt_thenUserReturnsToTheAi() throws Exception {
        createIntegration();
        modelCallsTool = true;
        UUID conversationId = startConversation();
        nativeTurn(conversationId, "get me a human");
        await(() -> chatBodies.size() == 1 && jdbc.queryForObject(
                "SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, conversationId) == 1);
        assertThat(chatBodies.get(0)).doesNotContain("request_human_handoff");
        assertThat(handoffCalls).isEmpty();

        perform(put("/api/v1/environments/" + envId + "/agents/" + agentId + "/handoff-settings").with(as(member)).with(csrf()),
                Map.of("allowHumanHandoff", true), 200);
        JsonNode settings = perform(get("/api/v1/environments/" + envId + "/agents/" + agentId + "/handoff-settings")
                .with(as(member)), null, 200);
        assertThat(settings.path("allowHumanHandoff").asBoolean()).isTrue();
        assertThat(settings.path("integrationEnabled").asBoolean()).isTrue();

        UUID second = startConversation();
        nativeTurn(second, "get me a human");
        await(() -> handoffCalls.size() == 1);
        await(() -> jdbc.queryForObject("SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, second) == 1);
        assertThat(chatBodies.get(1)).contains("request_human_handoff");
        assertThat(jdbc.queryForObject("SELECT trigger_source FROM conversation_handoffs WHERE conversation_id = ?",
                String.class, second)).isEqualTo("TOOL");
        assertThat(handoffCalls.get(0).body().path("context").path("summary").asText()).isEqualTo("Refund dispute");
        assertThat(handoffCalls.get(0).body().path("metadata").path("reason").asText()).isEqualTo("User asked for a human");
        assertThat(conversationStatus(second)).isEqualTo("HANDED_OVER");

        // return_to_voiceflow → POST /end, ENDED, AI resumes.
        String ext = externalId(second);
        handoffCalls.clear();
        HandoffPort.SessionContext ctx = new HandoffPort.SessionContext(projectId, envId, null, "u", "api", null);
        List<Map<String, Object>> traces = handoffPort.handleAction(second, "t9", JSON.readTree("{\"type\":\"return_to_voiceflow\"}"), ctx);
        assertThat(traces.get(0).get("type")).isEqualTo("live-agent-handoff");
        assertThat(handoffCalls).singleElement().satisfies(r -> {
            assertThat(r.path()).isEqualTo("/hs/conversations/" + ext + "/end");
            assertThat(r.body().path("timestamp").asText()).isNotBlank();
        });
        assertThat(handoffStatus(second)).isEqualTo("ENDED");
        assertThat(conversationStatus(second)).isEqualTo("ACTIVE");
    }

    @Test
    void createRetriesTransientFailures_andAFailedHandoffLeavesTheAiInCharge() throws Exception {
        createIntegration();
        UUID conversationId = startConversation();
        HandoffPort.SessionContext ctx = new HandoffPort.SessionContext(projectId, envId, null, "u", "api", null);

        createFailures.set(2);
        handoffPort.startHandoff(conversationId, "help", "s", ctx);
        assertThat(handoffCalls).hasSize(3);
        assertThat(handoffCalls.stream().map(r -> r.headers().get("idempotency")).distinct()).hasSize(1);
        assertThat(handoffStatus(conversationId)).isEqualTo("REQUESTED");
        // Already handed over: no second create call.
        assertThat(handoffPort.startHandoff(conversationId, "again", null, ctx).get(0).get("type")).isEqualTo("debug");
        assertThat(handoffCalls).hasSize(3);

        UUID other = startConversation();
        handoffCalls.clear();
        createFailures.set(1);
        createFailureStatus = 400;
        List<Map<String, Object>> traces = handoffPort.startHandoff(other, "help", null, ctx);
        assertThat(handoffCalls).hasSize(1);
        assertThat(traces).singleElement().satisfies(t -> assertThat(t.get("type")).isEqualTo("debug"));
        assertThat(handoffStatus(other)).isEqualTo("FAILED");
        assertThat(conversationStatus(other)).isEqualTo("ACTIVE");
        assertThat(handoffPort.isHandedOver(other)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_handoff_events WHERE conversation_id = ? AND kind = 'failed'",
                Integer.class, other)).isEqualTo(1);

        // Not configured → HandoffNotConfiguredException (→ 400 handoff_not_configured via the API).
        jdbc.update("UPDATE handoff_integrations SET enabled = false WHERE project_id = ?", projectId);
        perform(post("/api/v1/conversations/" + other + "/handoff").with(as(member)).with(csrf()), "{}", 400);
    }
}
