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

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The runtime transcript state API ({@code /state/transcript/{id}}, runtime-API-key auth) and
 * schema detection ({@code state_shape_observations} → {@code .../state-variables/suggestions})
 * against a real Postgres. Observation runs inline here ({@code async=false}) so assertions are
 * deterministic; no turn is run, so no model provider is needed.
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.public-base-url=http://app.test",
        "platform.state.schema-detection.async=false",
        "platform.state.schema-detection.min-occurrences=3"})
@AutoConfigureMockMvc
class TranscriptStateAndSchemaDetectionIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired RuntimeApiKeyService runtimeApiKeys;

    PlatformUser owner;
    PlatformUser member;
    UUID projectId;
    UUID otherProjectId;
    UUID envId;
    UUID agentId;
    String key;
    String keyPrefix;
    String otherKey;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("ts-owner-" + suffix, "ts-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("ts-member-" + suffix, "ts-member-" + suffix + "@acme.test", "Member", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "ts-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        projectId = UUID.randomUUID();
        otherProjectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Other', ?)", otherProjectId, org.id(), "other-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text) "
                + "VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', 'Hi {{state.customer_name}}')", agentId, envId);
        jdbc.update("INSERT INTO state_variable_declarations (environment_id, key, type, default_value) VALUES "
                + "(?, 'customer_name', 'STRING', '\"Guest\"'::jsonb), (?, 'tier', 'NUMBER', '1'::jsonb)", envId, envId);
        RuntimeApiKeyService.IssuedKey issued = runtimeApiKeys.issue(projectId, "rt");
        key = issued.plaintextValue();
        keyPrefix = issued.keyPrefix();
        otherKey = runtimeApiKeys.issue(otherProjectId, "other").plaintextValue();
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode perform(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String raw ? raw : objectMapper.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    UUID start(String body) throws Exception {
        JsonNode started = perform(post("/api/v1/environments/" + envId + "/agents/" + agentId + "/conversations")
                .with(as(member)).with(csrf()), body, 200);
        return UUID.fromString(started.path("id").asText());
    }

    String transcript(UUID id) {
        return "/state/transcript/" + id;
    }

    @Test
    void auth_noKey401_wrongProject404_unknownAndMalformed404() throws Exception {
        UUID conversationId = start(null);
        perform(get(transcript(conversationId)), null, 401);
        perform(get(transcript(conversationId)).header("Authorization", "rtk_live_bogus"), null, 401);
        perform(get(transcript(conversationId)).header("Authorization", otherKey), null, 404);
        perform(patch(transcript(conversationId) + "/variables").header("Authorization", otherKey), "{\"tier\":2}", 404);
        perform(put(transcript(conversationId)).header("Authorization", otherKey), "{\"variables\":{}}", 404);
        perform(delete(transcript(conversationId)).header("Authorization", otherKey), null, 404);
        perform(get(transcript(UUID.randomUUID())).header("Authorization", key), null, 404);
        perform(get("/state/transcript/not-a-uuid").header("Authorization", key), null, 404);
        // Session-chain CSRF never applies (stateless chain): a PATCH without a token works with a key.
        perform(patch(transcript(conversationId) + "/variables").header("Authorization", key), "{\"tier\":2}", 200);
        // The other project's key still can't see that it changed.
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'tier'",
                String.class, conversationId)).isEqualTo("2");
    }

    @Test
    void getPutPatchDelete_semantics_timelineActor_andAudit() throws Exception {
        UUID conversationId = start("{\"state\":{\"plan\":\"pro\"}}");

        JsonNode initial = perform(get(transcript(conversationId)).header("Authorization", key), null, 200);
        assertThat(initial.path("transcriptId").asText()).isEqualTo(conversationId.toString());
        assertThat(initial.path("variables")).isEqualTo(objectMapper.readTree(
                "{\"customer_name\":\"Guest\",\"plan\":\"pro\",\"tier\":1}"));
        assertThat(initial.path("updatedAt").isTextual()).isTrue();

        JsonNode patched = perform(patch(transcript(conversationId) + "/variables").header("Authorization", key),
                "{\"tier\":3,\"plan\":null,\"cart\":{\"items\":[1]}}", 200);
        assertThat(patched.path("variables")).isEqualTo(objectMapper.readTree(
                "{\"cart\":{\"items\":[1]},\"customer_name\":\"Guest\",\"tier\":3}"));

        JsonNode replaced = perform(put(transcript(conversationId)).header("Authorization", key),
                "{\"variables\":{\"customer_name\":\"Ada\"},\"stack\":[],\"storage\":{}}", 200);
        assertThat(replaced.path("variables")).isEqualTo(objectMapper.readTree("{\"customer_name\":\"Ada\"}"));

        JsonNode reset = perform(delete(transcript(conversationId)).header("Authorization", key), null, 200);
        assertThat(reset.path("variables")).isEqualTo(objectMapper.readTree("{\"customer_name\":\"Guest\",\"tier\":1}"));

        // Every runtime write is a STATE_UPDATE row with the key's actor label.
        List<String> actors = jdbc.queryForList("SELECT DISTINCT output->>'actor' FROM agent_execution_traces "
                + "WHERE conversation_id = ? AND span_type = 'STATE_UPDATE' AND output->>'actor' IS NOT NULL", String.class, conversationId);
        assertThat(actors).containsExactly("runtime:" + keyPrefix);
        JsonNode timeline = perform(get("/api/v1/conversations/" + conversationId + "/timeline").with(as(member)), null, 200);
        assertThat(timeline.toString()).contains("\"cart\"").contains("runtime:" + keyPrefix);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'conversation.state.update' "
                + "AND actor_id = ?", Integer.class, conversationId, "runtime:" + keyPrefix)).isEqualTo(3);
    }

    @Test
    void validation400s_andEndedConversation409() throws Exception {
        UUID conversationId = start(null);
        String vars = transcript(conversationId) + "/variables";
        assertThat(perform(patch(vars).header("Authorization", key), "{\"bad-key\":1}", 400).path("field").asText())
                .isEqualTo("variables.bad-key");
        JsonNode badType = perform(patch(vars).header("Authorization", key), "{\"tier\":\"gold\"}", 400);
        assertThat(badType.path("field").asText()).isEqualTo("variables.tier");
        assertThat(badType.path("message").asText()).contains("NUMBER");
        assertThat(perform(patch(vars).header("Authorization", key), "[1]", 400).path("field").asText()).isEqualTo("variables");
        assertThat(perform(patch(vars).header("Authorization", key),
                Map.of("blob", "x".repeat(70_000)), 400).path("field").asText()).isEqualTo("variables");
        assertThat(perform(put(transcript(conversationId)).header("Authorization", key), "{\"stack\":[]}", 400)
                .path("field").asText()).isEqualTo("variables");

        jdbc.update("UPDATE conversations SET status = 'ENDED' WHERE id = ?", conversationId);
        assertThat(perform(patch(vars).header("Authorization", key), "{\"tier\":2}", 409).path("errorCode").asText())
                .isEqualTo("CONVERSATION_ENDED");
        perform(delete(transcript(conversationId)).header("Authorization", key), null, 409);
        perform(get(transcript(conversationId)).header("Authorization", key), null, 200);
    }

    @Test
    void schemaDetection_suggestsRepeatedKeys_redacts_mergesShapes_declaresAndDismisses() throws Exception {
        start("{\"state\":{\"plan\":\"pro\",\"profile\":{\"name\":\"A\",\"age\":30},\"api_token\":\"s3cret\"}}");
        start("{\"state\":{\"plan\":\"team\",\"profile\":{\"name\":\"B\"},\"api_token\":\"s3cret2\"}}");
        UUID third = start("{\"state\":{\"plan\":null,\"profile\":{\"name\":\"C\",\"age\":41}}}");
        perform(patch(transcript(third) + "/variables").header("Authorization", key), "{\"api_token\":\"t3\",\"rare\":1}", 200);

        String suggestionsPath = "/api/v1/environments/" + envId + "/state-variables/suggestions";
        JsonNode suggestions = perform(get(suggestionsPath).with(as(member)), null, 200);
        Map<String, JsonNode> byKey = new java.util.HashMap<>();
        suggestions.forEach(s -> byKey.put(s.path("key").asText(), s));
        assertThat(byKey.keySet()).containsExactlyInAnyOrder("plan", "profile", "api_token");

        JsonNode plan = byKey.get("plan");
        assertThat(plan.path("inferredType").asText()).isEqualTo("string|null");
        assertThat(plan.path("inconsistent").asBoolean()).isTrue();
        assertThat(plan.path("suggestedType").asText()).isEqualTo("STRING");
        assertThat(plan.path("occurrences").asLong()).isEqualTo(3);
        assertThat(plan.path("presenceRatio").asDouble()).isEqualTo(0.75); // 3 of 4 observed payloads
        assertThat(plan.path("examples")).hasSize(2);

        JsonNode profile = byKey.get("profile").path("shape");
        assertThat(profile.path("seen").asLong()).isEqualTo(3);
        assertThat(profile.path("properties").path("name").path("seen").asLong()).isEqualTo(3);
        assertThat(profile.path("properties").path("age").path("seen").asLong()).isEqualTo(2);
        assertThat(profile.path("properties").path("age").path("type").asText()).isEqualTo("integer");

        JsonNode token = byKey.get("api_token");
        assertThat(token.path("redacted").asBoolean()).isTrue();
        assertThat(token.path("examples")).isEmpty();
        assertThat(token.path("sources").toString()).contains("start").contains("transcript");
        assertThat(jdbc.queryForObject("SELECT examples::text FROM state_shape_observations WHERE environment_id = ? "
                + "AND key = 'api_token'", String.class, envId)).isEqualTo("[]");

        // MEMBER can read but not act.
        perform(post(suggestionsPath + "/plan/declare").with(as(member)).with(csrf()), null, 403);
        perform(post(suggestionsPath + "/plan/dismiss").with(as(member)).with(csrf()), null, 403);

        JsonNode declared = perform(post(suggestionsPath + "/profile/declare").with(as(owner)).with(csrf()), null, 201);
        assertThat(declared.path("type").asText()).isEqualTo("OBJECT");
        assertThat(declared.path("description").asText()).contains("3 initializations");
        assertThat(declared.path("defaultValue").isNull() || declared.path("defaultValue").isMissingNode()).isTrue();
        perform(post(suggestionsPath + "/api_token/dismiss").with(as(owner)).with(csrf()), null, 204);
        perform(post(suggestionsPath + "/nope/dismiss").with(as(owner)).with(csrf()), null, 404);

        JsonNode after = perform(get(suggestionsPath).with(as(member)), null, 200);
        assertThat(after.findValuesAsText("key")).containsExactly("plan");

        // A declared key whose history disagrees with the declaration surfaces as a mismatch warning.
        jdbc.update("UPDATE state_variable_declarations SET type = 'NUMBER' WHERE environment_id = ? AND key = 'profile'", envId);
        JsonNode mismatch = perform(get(suggestionsPath).with(as(member)), null, 200);
        assertThat(mismatch.get(0).path("key").asText()).isEqualTo("profile");
        assertThat(mismatch.get(0).path("declared").asBoolean()).isTrue();
        assertThat(mismatch.get(0).path("declaredTypeMismatch").asBoolean()).isTrue();
        assertThat(mismatch.get(0).path("declaredType").asText()).isEqualTo("NUMBER");
    }

    @Test
    void declareNeedsAnExplicitTypeWhenAmbiguous() throws Exception {
        start("{\"state\":{\"code\":1}}");
        start("{\"state\":{\"code\":\"A\"}}");
        start("{\"state\":{\"code\":2}}");
        String path = "/api/v1/environments/" + envId + "/state-variables/suggestions/code/declare";
        assertThat(perform(post(path).with(as(owner)).with(csrf()), null, 400).path("field").asText()).isEqualTo("type");
        JsonNode declared = perform(post(path).with(as(owner)).with(csrf()),
                "{\"type\":\"string\",\"defaultValue\":\"none\"}", 201);
        assertThat(declared.path("type").asText()).isEqualTo("STRING");
        assertThat(declared.path("defaultValue").asText()).isEqualTo("none");
    }
}
