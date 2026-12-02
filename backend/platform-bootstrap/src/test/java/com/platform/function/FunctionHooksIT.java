package com.platform.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.function.FunctionHookService;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The synchronous function hooks (docs/functions.md "Conversation hooks") against a real Postgres
 * (Flyway incl. V12_6), a streaming mock OpenAI-compatible model and a local webhook receiver:
 * <ul>
 *   <li>{@code conversation.started}: both native start endpoints return the opening messages in slug
 *       order, they are stored as {@code source=function} assistant messages, fire {@code message.sent},
 *       and run once per conversation (the lifecycle index + {@code ON CONFLICT});</li>
 *   <li>{@code turn.started}: a false guard records no run, then one run per turn (excluded from that
 *       index), and its {@code variables} reach the model's prompt on the same turn.</li>
 * </ul>
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.public-base-url=http://app.test",
        "platform.webhooks.allow-private-targets=true"})
@AutoConfigureMockMvc
class FunctionHooksIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String FAKE_KEY = "fake-provider-key-456";
    static HttpServer provider;
    static HttpServer hooks;
    static final List<String> chatBodies = new CopyOnWriteArrayList<>();
    static final List<String> hookBodies = new CopyOnWriteArrayList<>();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired FunctionHookService functionHooks;
    @Autowired com.platform.application.crypto.AesGcmCipher cipher;

    PlatformUser member;
    UUID envId;
    UUID agentId;

    @BeforeAll
    static void startServers() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", ex -> {
            chatBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Sure.\"},\"finish_reason\":null}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8));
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
        PlatformUser owner = users.createUser("hk-owner-" + suffix, "hk-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("hk-member-" + suffix, "hk-member-" + suffix + "@acme.test", "Member", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "hk-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        UUID projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt(FAKE_KEY));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + provider.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                        + "VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', ?, ?)", agentId, envId,
                "Be brief. Turns so far: {{state.user_turns | default:\"none\"}}.", modelConfigId);
        jdbc.update("UPDATE environments SET main_agent_id = ? WHERE id = ?", agentId, envId);
        jdbc.update("INSERT INTO webhook_subscriptions (environment_id, url, secret, event_types) VALUES (?, ?, ?, ?::jsonb)",
                envId, "http://127.0.0.1:" + hooks.getAddress().getPort() + "/hook", cipher.encryptToBase64("whsec"),
                "[\"message.sent\"]");

        // Inserted in reverse slug order: the hooks run in slug order regardless.
        function("b-notice", "conversation.started", null,
                "[{\"id\":\"done\",\"type\":\"end\",\"output\":\"{{ {'message': 'This chat is recorded.'} }}\"}]");
        function("a-greeting", "conversation.started", null,
                "[{\"id\":\"done\",\"type\":\"end\",\"output\":\"Hello! How can I help?\"}]");
        function("turn-counter", "turn.started", "$count(transcript.messages[role = 'user']) > 1",
                "[{\"id\":\"done\",\"type\":\"end\",\"output\":"
                        + "\"{{ {'variables': {'user_turns': $count(transcript.messages[role = 'user'])}} }}\"}]");
    }

    void function(String slug, String trigger, String when, String steps) {
        String triggers = when == null ? "[{\"on\":\"" + trigger + "\"}]"
                : "[{\"on\":\"" + trigger + "\",\"when\":\"" + when + "\"}]";
        String definition = "{\"slug\":\"" + slug + "\",\"triggers\":" + triggers + ",\"steps\":" + steps + "}";
        jdbc.update("INSERT INTO functions (environment_id, slug, file_path, name, definition, trigger_types) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb)", envId, slug, "functions/" + slug + "/function.yaml",
                slug, definition, "[\"" + trigger + "\"]");
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode start(String path) throws Exception {
        MvcResult result = mvc.perform(post(path).with(as(member)).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    /** One user turn over the real SSE endpoint; waits for the model reply to be stored. */
    void turn(UUID conversationId, String message, int expectedReplies) throws Exception {
        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream")
                        .param("message", message).with(as(member)))
                .andExpect(request().asyncStarted());
        await(() -> count("SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant' "
                + "AND (metadata IS NULL OR metadata->>'source' IS NULL)", conversationId) >= expectedReplies, "reply " + expectedReplies);
        // The turn's own bookkeeping (IDLE) finishes right after the reply row; give it a moment.
        await(() -> "IDLE".equals(jdbc.queryForObject("SELECT current_state FROM conversations WHERE id = ?",
                String.class, conversationId)), "turn end");
    }

    @Test
    void conversationStarted_onBothStartEndpoints_slugOrder_onceAndWebhooks() throws Exception {
        JsonNode agentStart = start("/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations");
        UUID conversationId = UUID.fromString(agentStart.path("id").asText());
        assertThat(agentStart.path("openingMessages")).hasSize(2);
        assertThat(agentStart.path("openingMessages").get(0).path("content").asText()).isEqualTo("Hello! How can I help?");
        assertThat(agentStart.path("openingMessages").get(0).path("functionSlug").asText()).isEqualTo("a-greeting");
        assertThat(agentStart.path("openingMessages").get(1).path("content").asText()).isEqualTo("This chat is recorded.");

        assertThat(jdbc.queryForList("SELECT content FROM conversation_messages WHERE conversation_id = ? "
                + "AND role = 'assistant' AND metadata->>'source' = 'function' ORDER BY created_at", String.class, conversationId))
                .containsExactly("Hello! How can I help?", "This chat is recorded.");
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'conversation.started' "
                + "AND status = 'SUCCEEDED'", conversationId)).isEqualTo(2);

        // Once per conversation: running the hook again claims nothing (unique index + ON CONFLICT).
        assertThat(functionHooks.onConversationStarted(conversationId)).isEmpty();
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'conversation.started'",
                conversationId)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND metadata->>'source' = 'function'",
                conversationId)).isEqualTo(2);

        // message.sent for each opening message, like any other assistant reply.
        await(() -> hookBodies.stream().filter(b -> b.contains("This chat is recorded.")).count() == 1, "message.sent webhooks");
        assertThat(hookBodies).anySatisfy(body -> {
            JsonNode json = objectMapper.readTree(body);
            assertThat(json.path("event").asText()).isEqualTo("message.sent");
            assertThat(json.path("data").path("role").asText()).isEqualTo("assistant");
            assertThat(json.path("data").path("content").asText()).isEqualTo("Hello! How can I help?");
            assertThat(json.path("data").path("source").asText()).isEqualTo("function");
            assertThat(json.path("conversationId").asText()).isEqualTo(conversationId.toString());
        });

        // The environment-level start (main agent) returns them too.
        JsonNode envStart = start("/api/v1/environments/" + envId + "/conversations");
        assertThat(envStart.path("openingMessages")).extracting(m -> m.path("functionSlug").asText())
                .containsExactly("a-greeting", "b-notice");
    }

    @Test
    void turnStarted_falseGuardRecordsNothing_thenOneRunPerTurn_andVariablesReachTheSameTurn() throws Exception {
        UUID conversationId = UUID.fromString(
                start("/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations").path("id").asText());

        // Turn 1: the guard (more than one user message) is false → no run row at all.
        turn(conversationId, "hello", 1);
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'turn.started'",
                conversationId)).isZero();
        assertThat(chatBodies.get(0)).contains("Turns so far: none.");
        // History starts with the opening messages: the neutral marker keeps the user-first order.
        assertThat(chatBodies.get(0)).contains("[conversation opened]");

        // Turns 2 and 3: one run each (turn.started is outside the idempotency index), merged before the model call.
        turn(conversationId, "and another thing", 2);
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'turn.started' "
                + "AND status = 'SUCCEEDED'", conversationId)).isEqualTo(1);
        assertThat(chatBodies.get(1)).contains("Turns so far: 2.");

        turn(conversationId, "one more", 3);
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'turn.started'",
                conversationId)).isEqualTo(2);
        assertThat(chatBodies.get(2)).contains("Turns so far: 3.");
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'user_turns'",
                String.class, conversationId)).isEqualTo("3");
        // The opening messages are never re-run by later turns.
        assertThat(count("SELECT count(*) FROM function_runs WHERE conversation_id = ? AND trigger = 'conversation.started'",
                conversationId)).isEqualTo(2);
    }
}
