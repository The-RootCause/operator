package com.platform.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.RuntimeApiKeyService;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Initial conversation state end to end against a real Postgres and a mocked OpenAI-compatible
 * provider (JDK {@code HttpServer}, as in {@code ModelConnectionsIT}) that records every chat
 * request body, so the test can assert what the model was actually sent: the platform start
 * endpoint's {@code state} (merged over declared defaults, validated, returned), the first turn's
 * {@code {{state.*}}} instruction rendering, {@code GET}/{@code PATCH .../state} with org access,
 * and the Voiceflow interact {@code state.variables} seed/merge.
 */
@Testcontainers
@SpringBootTest(properties = "platform.public-base-url=http://app.test")
@AutoConfigureMockMvc
class ConversationInitialStateIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String GOOD_KEY = "good-key-1234";
    static HttpServer provider;
    static final List<String> chatBodies = new CopyOnWriteArrayList<>();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired RuntimeApiKeyService runtimeApiKeys;
    @Autowired com.platform.application.crypto.AesGcmCipher cipher;

    PlatformUser member;
    PlatformUser outsider;
    UUID projectId;
    UUID envId;
    UUID agentId;

    @BeforeAll
    static void startProvider() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            chatBodies.add(body);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hi there\"},\"finish_reason\":null}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                        + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8));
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
        chatBodies.clear();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser owner = users.createUser("st-owner-" + suffix, "st-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("st-member-" + suffix, "st-member-" + suffix + "@acme.test", "Member", "pw", true);
        outsider = users.createUser("st-out-" + suffix, "st-out-" + suffix + "@other.test", "Out", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "st-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt(GOOD_KEY));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + provider.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                        + "VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', ?, ?)", agentId, envId,
                "Customer: {{state.customer_name}}. Tier: {{state.tier}}. Plan: {{state.plan | default:\"none\"}}.",
                modelConfigId);
        jdbc.update("INSERT INTO state_variable_declarations (environment_id, key, type, default_value) VALUES "
                + "(?, 'customer_name', 'STRING', '\"Guest\"'::jsonb), (?, 'tier', 'NUMBER', '1'::jsonb)", envId, envId);
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode perform(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    String startPath() {
        return "/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations";
    }

    @Test
    void startWithInitialState_mergedOverDefaults_persisted_andVisibleToTheFirstTurn() throws Exception {
        JsonNode started = perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"customer_name\":\"Ada\",\"plan\":\"pro\"}}"), 200);
        UUID conversationId = UUID.fromString(started.path("id").asText());
        assertThat(started.path("state")).isEqualTo(objectMapper.readTree(
                "{\"customer_name\":\"Ada\",\"plan\":\"pro\",\"tier\":1}"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_state WHERE conversation_id = ?",
                Integer.class, conversationId)).isEqualTo(3);
        // Seeding is on the timeline: one STATE_UPDATE per key, with its source.
        assertThat(jdbc.queryForList("SELECT output->>'source' FROM agent_execution_traces WHERE conversation_id = ? "
                + "AND span_type = 'STATE_UPDATE' ORDER BY output->>'key'", String.class, conversationId))
                .containsExactly("initial", "initial", "default");

        // No body at all still works and returns just the defaults.
        JsonNode plain = perform(post(startPath()).with(as(member)).with(csrf()), null, 200);
        assertThat(plain.path("state")).isEqualTo(objectMapper.readTree("{\"customer_name\":\"Guest\",\"tier\":1}"));

        // First turn through the real SSE endpoint. Only the request is started here (not
        // asyncDispatch'ed: re-dispatching under MockMvc trips Spring Session JDBC's session
        // re-insert); the turn itself runs to completion and persists the assistant reply.
        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream")
                        .param("message", "hello").with(as(member)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted());
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline && jdbc.queryForObject(
                "SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, conversationId) == 0) {
            Thread.sleep(100);
        }
        assertThat(jdbc.queryForObject("SELECT content FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                String.class, conversationId)).isEqualTo("Hi there");
        assertThat(chatBodies).hasSize(1);
        assertThat(chatBodies.get(0)).contains("Customer: Ada. Tier: 1. Plan: pro.");
    }

    @Test
    void invalidInitialState_is400WithAField_andCreatesNoConversation() throws Exception {
        int before = jdbc.queryForObject("SELECT count(*) FROM conversations WHERE agent_id = ?", Integer.class, agentId);

        JsonNode badKey = perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"bad-key\":1}}"), 400);
        assertThat(badKey.path("field").asText()).isEqualTo("state.bad-key");

        JsonNode badType = perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"tier\":\"gold\"}}"), 400);
        assertThat(badType.path("field").asText()).isEqualTo("state.tier");
        assertThat(badType.path("message").asText()).contains("NUMBER");

        JsonNode tooBig = perform(post(startPath()).with(as(member)).with(csrf()),
                java.util.Map.of("state", java.util.Map.of("blob", "x".repeat(70_000))), 400);
        assertThat(tooBig.path("field").asText()).isEqualTo("state");

        JsonNode notObject = perform(post("/api/v1/environments/" + envId + "/conversations").with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":[1]}"), 400);
        assertThat(notObject.path("field").asText()).isEqualTo("state");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations WHERE agent_id = ?", Integer.class, agentId))
                .isEqualTo(before);
    }

    @Test
    void getAndPatchState_mergeSemantics_auditAndTimeline_outsider404() throws Exception {
        JsonNode started = perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"plan\":\"pro\"}}"), 200);
        String statePath = "/api/v1/conversations/" + started.path("id").asText() + "/state";

        JsonNode current = perform(get(statePath).with(as(member)), null, 200);
        assertThat(current.path("state")).isEqualTo(objectMapper.readTree(
                "{\"customer_name\":\"Guest\",\"plan\":\"pro\",\"tier\":1}"));

        JsonNode patched = perform(patch(statePath).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"tier\":3,\"plan\":null,\"note\":{\"a\":1}}}"), 200);
        assertThat(patched.path("state")).isEqualTo(objectMapper.readTree(
                "{\"customer_name\":\"Guest\",\"note\":{\"a\":1},\"tier\":3}"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'conversation.state.update'",
                Integer.class, UUID.fromString(started.path("id").asText()))).isEqualTo(1);
        JsonNode timeline = perform(get("/api/v1/conversations/" + started.path("id").asText() + "/timeline").with(as(member)), null, 200);
        assertThat(timeline.toString()).contains("\"note\"");

        JsonNode badType = perform(patch(statePath).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"customer_name\":42}}"), 400);
        assertThat(badType.path("field").asText()).isEqualTo("state.customer_name");

        perform(get(statePath).with(as(outsider)), null, 404);
        perform(patch(statePath).with(as(outsider)).with(csrf()), objectMapper.readTree("{\"state\":{\"tier\":2}}"), 404);
        perform(get("/api/v1/conversations/" + UUID.randomUUID() + "/state").with(as(member)), null, 404);
    }

    @Test
    void voiceflowInteract_launchSeedsStateVariables_laterTurnMergesBeforeRunning() throws Exception {
        String key = runtimeApiKeys.issue(projectId, "vf").plaintextValue();
        String userId = "vf-user-" + UUID.randomUUID();
        String path = "/state/user/" + userId + "/interact?agentId=" + agentId;

        perform(post(path).header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"launch\"},\"state\":{\"variables\":{\"customer_name\":\"Lin\"}}}"), 200);
        UUID conversationId = jdbc.queryForObject(
                "SELECT id FROM conversations WHERE agent_id = ? AND principal_id = ?", UUID.class, agentId, userId);
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'customer_name'",
                String.class, conversationId)).isEqualTo("\"Lin\"");

        JsonNode traces = perform(post(path).header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"text\",\"payload\":\"hi\"},\"state\":{\"variables\":{\"plan\":\"team\",\"tier\":2}}}"), 200);
        assertThat(traces.get(0).path("type").asText()).isEqualTo("text");
        assertThat(chatBodies).hasSize(1);
        assertThat(chatBodies.get(0)).contains("Customer: Lin. Tier: 2. Plan: team.");
        // Still one session for this user.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations WHERE agent_id = ? AND principal_id = ?",
                Integer.class, agentId, userId)).isEqualTo(1);

        JsonNode bad = perform(post(path).header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"text\",\"payload\":\"hi\"},\"state\":{\"variables\":{\"tier\":true}}}"), 400);
        assertThat(bad.path("field").asText()).isEqualTo("state.variables.tier");
    }
}
