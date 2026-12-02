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
 * System variables and the replay clock pin end to end (docs/system-variables.md): native start
 * {@code clockOverride}/{@code clockFrozen}, {@code GET .../system-variables} shape, the pinned
 * clock in the model's rendered instructions, creation-only reserved keys (400 everywhere else),
 * and the Voiceflow-compatible {@code state.variables.__clock_*} keys.
 *
 * <p>Setup copied from {@code ConversationInitialStateIT}:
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
class ConversationClockIT {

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
                "Today is {{system.vf_weekday}} {{system.vf_date}} ({{system.vf_timezone}}), turn {{system.turn}}.",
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


    String sysPath(UUID conversationId) {
        return "/api/v1/conversations/" + conversationId + "/system-variables";
    }

    @Test
    void frozenPin_endpointShape_renderedInPrompt_stateStaysRaw() throws Exception {
        JsonNode started = perform(post(startPath()).with(as(member)).with(csrf()), objectMapper.readTree(
                "{\"state\":{\"timezone\":\"Europe/Paris\",\"locale\":\"fr-FR\"},"
                        + "\"clockOverride\":\"2030-01-02T03:04:05Z\",\"clockFrozen\":true}"), 200);
        UUID conversationId = UUID.fromString(started.path("id").asText());
        // State is raw: only what the caller/defaults put there, no computed keys.
        assertThat(started.path("state")).isEqualTo(objectMapper.readTree(
                "{\"customer_name\":\"Guest\",\"locale\":\"fr-FR\",\"tier\":1,\"timezone\":\"Europe/Paris\"}"));

        JsonNode sys = perform(get(sysPath(conversationId)).with(as(member)), null, 200);
        JsonNode values = sys.path("values");
        assertThat(values.path("vf_now_utc").asText()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(values.path("vf_now").asText()).isEqualTo("2030-01-02T04:04:05+01:00");
        assertThat(values.path("vf_date").asText()).isEqualTo("2030-01-02");
        assertThat(values.path("vf_time").asText()).isEqualTo("04:04");
        assertThat(values.path("vf_weekday").asText()).isEqualTo("Wednesday");
        assertThat(values.path("vf_timezone").asText()).isEqualTo("Europe/Paris");
        assertThat(values.path("vf_epoch_ms").asLong()).isEqualTo(java.time.Instant.parse("2030-01-02T03:04:05Z").toEpochMilli());
        assertThat(values.path("conversation_id").asText()).isEqualTo(conversationId.toString());
        assertThat(values.path("environment_id").asText()).isEqualTo(envId.toString());
        assertThat(values.path("turn").asInt()).isZero();
        assertThat(values.path("locale").asText()).isEqualTo("fr-FR");
        assertThat(values.path("clock_pinned").asBoolean()).isTrue();
        JsonNode clock = sys.path("clock");
        assertThat(clock.path("mode").asText()).isEqualTo("frozen");
        assertThat(clock.path("pinned").asBoolean()).isTrue();
        assertThat(clock.path("frozen").asBoolean()).isTrue();
        assertThat(clock.path("override").asText()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(clock.path("now").asText()).isEqualTo("2030-01-02T03:04:05Z");
        assertThat(clock.has("wallNow")).isTrue();
        assertThat(clock.has("createdAt")).isTrue();

        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream")
                        .param("message", "hello").with(as(member)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted());
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline && jdbc.queryForObject(
                "SELECT count(*) FROM conversation_messages WHERE conversation_id = ? AND role = 'assistant'",
                Integer.class, conversationId) == 0) {
            Thread.sleep(100);
        }
        assertThat(chatBodies).hasSize(1);
        assertThat(chatBodies.get(0)).contains("Today is Wednesday 2030-01-02 (Europe/Paris), turn 1.");
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("turn").asInt())
                .isEqualTo(1);
        // Nothing computed was written into state.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_state WHERE conversation_id = ? "
                + "AND (key LIKE 'vf\\_%' OR key LIKE '\\_\\_clock%')", Integer.class, conversationId)).isZero();

        perform(get(sysPath(conversationId)).with(as(outsider)), null, 404);
        perform(get(sysPath(UUID.randomUUID())).with(as(member)), null, 404);
    }

    @Test
    void turnCountsUserTurns_notHopsDelegationsOrRelayedMessages() throws Exception {
        JsonNode started = perform(post(startPath()).with(as(member)).with(csrf()), null, 200);
        UUID conversationId = UUID.fromString(started.path("id").asText());
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("turn").asInt())
                .isZero();

        jdbc.update("INSERT INTO conversation_messages (conversation_id, role, content, created_at) VALUES (?, 'user', 'one', now())",
                conversationId);
        // Extra top-level model calls inside the same turn (agent hops/transfers) and a delegated child's call.
        for (int i = 0; i < 3; i++) {
            jdbc.update("INSERT INTO agent_execution_traces (conversation_id, agent_id, span_type, started_at) "
                    + "VALUES (?, ?, 'LLM_CALL', now())", conversationId, agentId);
        }
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("turn").asInt())
                .isEqualTo(1);

        // A message relayed to a human agent during a handoff is not an AI turn.
        jdbc.update("INSERT INTO conversation_messages (conversation_id, role, content, metadata, created_at) "
                + "VALUES (?, 'user', 'relayed', '{\"handoff\":{\"id\":\"h\",\"relayed\":true}}'::jsonb, now())", conversationId);
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("turn").asInt())
                .isEqualTo(1);

        jdbc.update("INSERT INTO conversation_messages (conversation_id, role, content, metadata, created_at) "
                + "VALUES (?, 'user', 'two', '{\"attachments\":[]}'::jsonb, now())", conversationId);
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("turn").asInt())
                .isEqualTo(2);
    }

    @Test
    void advancingPin_andWallClockDefault() throws Exception {
        java.time.Instant override = java.time.Instant.parse("2031-06-15T12:00:00Z");
        JsonNode started = perform(post("/api/v1/environments/" + envId + "/conversations").with(as(member)).with(csrf()),
                objectMapper.readTree("{\"clockOverride\":\"2031-06-15T14:00:00+02:00\"}"), 200);
        JsonNode sys = perform(get(sysPath(UUID.fromString(started.path("id").asText()))).with(as(member)), null, 200);
        assertThat(sys.path("clock").path("mode").asText()).isEqualTo("advancing");
        assertThat(sys.path("clock").path("override").asText()).isEqualTo(override.toString());
        java.time.Instant now = java.time.Instant.parse(sys.path("clock").path("now").asText());
        assertThat(now).isBetween(override, override.plusSeconds(60));
        assertThat(sys.path("values").path("vf_timezone").asText()).isEqualTo("UTC");

        JsonNode plain = perform(post(startPath()).with(as(member)).with(csrf()), null, 200);
        JsonNode wall = perform(get(sysPath(UUID.fromString(plain.path("id").asText()))).with(as(member)), null, 200);
        assertThat(wall.path("clock").path("mode").asText()).isEqualTo("wall");
        assertThat(wall.path("clock").path("pinned").asBoolean()).isFalse();
        assertThat(wall.path("clock").path("override").isNull()).isTrue();
        assertThat(java.time.Instant.parse(wall.path("values").path("vf_now_utc").asText()))
                .isBetween(java.time.Instant.now().minusSeconds(60), java.time.Instant.now().plusSeconds(5));
    }

    @Test
    void clockIsCreationOnly_everyOtherWriterIs400() throws Exception {
        int before = jdbc.queryForObject("SELECT count(*) FROM conversations WHERE agent_id = ?", Integer.class, agentId);
        assertThat(perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"clockOverride\":\"yesterday\"}"), 400).path("field").asText())
                .isEqualTo("clockOverride");
        assertThat(perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"clockFrozen\":\"yes\"}"), 400).path("field").asText())
                .isEqualTo("clockFrozen");
        // The reserved runtime keys are not a native start field.
        assertThat(perform(post(startPath()).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"__clock_override\":\"2030-01-01T00:00:00Z\"}}"), 400)
                .path("field").asText()).isEqualTo("state.__clock_override");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations WHERE agent_id = ?", Integer.class, agentId))
                .isEqualTo(before);

        JsonNode started = perform(post(startPath()).with(as(member)).with(csrf()), null, 200);
        String statePath = "/api/v1/conversations/" + started.path("id").asText() + "/state";
        JsonNode patched = perform(patch(statePath).with(as(member)).with(csrf()),
                objectMapper.readTree("{\"state\":{\"__clock_frozen\":true}}"), 400);
        assertThat(patched.path("field").asText()).isEqualTo("state.__clock_frozen");
        assertThat(patched.path("message").asText()).contains("reserved");
    }

    @Test
    void voiceflowInteract_reservedKeysPinAtCreation_strippedFromState_rejectedLater() throws Exception {
        String key = runtimeApiKeys.issue(projectId, "vf").plaintextValue();
        String userId = "vf-clock-" + UUID.randomUUID();
        String path = "/state/user/" + userId + "/interact?agentId=" + agentId;

        perform(post(path).header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"launch\"},\"state\":{\"variables\":{\"customer_name\":\"Lin\","
                        + "\"__clock_override\":\"2029-12-31T23:59:00Z\",\"__clock_frozen\":true}}}"), 200);
        UUID conversationId = jdbc.queryForObject(
                "SELECT id FROM conversations WHERE agent_id = ? AND principal_id = ?", UUID.class, agentId, userId);
        assertThat(jdbc.queryForObject("SELECT clock_frozen FROM conversations WHERE id = ?", Boolean.class, conversationId))
                .isTrue();
        assertThat(jdbc.queryForList("SELECT key FROM conversation_state WHERE conversation_id = ? ORDER BY key",
                String.class, conversationId)).containsExactly("customer_name", "tier");
        assertThat(perform(get(sysPath(conversationId)).with(as(member)), null, 200).path("values").path("vf_now_utc")
                .asText()).isEqualTo("2029-12-31T23:59:00Z");

        JsonNode bad = perform(post(path).header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"text\",\"payload\":\"hi\"},\"state\":{\"variables\":{\"__clock_override\":"
                        + "\"2020-01-01T00:00:00Z\"}}}"), 400);
        assertThat(bad.path("field").asText()).isEqualTo("state.variables.__clock_override");
        assertThat(chatBodies).isEmpty();

        JsonNode malformed = perform(post("/state/user/vf-clock-" + UUID.randomUUID() + "/interact?agentId=" + agentId)
                .header("Authorization", key).header("versionID", "main"), objectMapper.readTree(
                "{\"request\":{\"type\":\"launch\"},\"state\":{\"variables\":{\"__clock_frozen\":\"no\"}}}"), 400);
        assertThat(malformed.path("field").asText()).isEqualTo("state.variables.__clock_frozen");
    }
}
