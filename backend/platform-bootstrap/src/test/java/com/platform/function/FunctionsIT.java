package com.platform.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Functions end to end (docs/functions.md) against a real Postgres and a mocked non-streaming
 * OpenAI-compatible provider: validate, test-first create/change/delete on a gitless project,
 * manual runs (llm with output.schema + set_state + transform), run history and org access, the
 * runtime API-key endpoint, and {@code POST /conversations/{id}/end} firing an idempotent
 * {@code transcript.ended} run (plus a SKIPPED one when the guard is false).
 */
@Testcontainers
@SpringBootTest(properties = "platform.public-base-url=http://app.test")
@AutoConfigureMockMvc
class FunctionsIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String FAKE_KEY = "fake-provider-key-123";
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
    UUID modelConfigId;
    UUID conversationId;

    @BeforeAll
    static void startProvider() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            chatBodies.add(body);
            String content = "{\\\"resolved\\\": false, \\\"reason\\\": \\\"customer still waiting\\\"}";
            String response = "{\"id\":\"c1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\","
                    + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},"
                    + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":42,\"completion_tokens\":7,\"total_tokens\":49}}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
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
        PlatformUser owner = users.createUser("fn-owner-" + suffix, "fn-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("fn-member-" + suffix, "fn-member-" + suffix + "@acme.test", "Member", "pw", true);
        outsider = users.createUser("fn-out-" + suffix, "fn-out-" + suffix + "@other.test", "Out", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "fn-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        agentId = UUID.randomUUID();
        modelConfigId = UUID.randomUUID();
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
                + "VALUES (?, ?, 'helper', 'agents/helper/agent.yaml', 'Helper', 'Be brief.', ?)", agentId, envId, modelConfigId);
        conversationId = newConversation(3);
        jdbc.update("INSERT INTO conversation_state (conversation_id, key, value) VALUES (?, 'tier', '\"gold\"'::jsonb)",
                conversationId);
    }

    UUID newConversation(int messages) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO conversations (id, agent_id, environment_id, principal_id) VALUES (?, ?, ?, 'end-user')",
                id, agentId, envId);
        for (int i = 0; i < messages; i++) {
            jdbc.update("INSERT INTO conversation_messages (conversation_id, role, content, created_at) "
                            + "VALUES (?, ?, ?, now() + (? * interval '1 millisecond'))",
                    id, i % 2 == 0 ? "user" : "assistant", "message " + i, i);
        }
        return id;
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

    ObjectNode definition(String slug, String guard) throws Exception {
        String triggers = guard == null ? "[{\"on\":\"transcript.ended\"}]"
                : "[{\"on\":\"transcript.ended\",\"when\":\"" + guard + "\"}]";
        return (ObjectNode) objectMapper.readTree("""
                {
                  "slug": "%s",
                  "name": "Classify outcome",
                  "params": { "language": { "type": "string", "default": "en" } },
                  "triggers": %s,
                  "steps": [
                    { "id": "classify", "type": "llm", "modelConfig": "%s",
                      "prompt": "Language: {{ params.language }}\\n{{ transcript.text }}",
                      "output": { "schema": { "type": "object", "required": ["resolved", "reason"],
                        "properties": { "resolved": { "type": "boolean" }, "reason": { "type": "string" } } } },
                      "next": "route" },
                    { "id": "route", "type": "if",
                      "when": "steps.classify.resolved = false and state.tier = 'gold'",
                      "then": "escalate", "else": "done" },
                    { "id": "escalate", "type": "set_state",
                      "values": { "needs_followup": true, "followup_reason": "{{ steps.classify.reason }}" },
                      "next": "done" },
                    { "id": "done", "type": "transform",
                      "expression": "{ 'resolved': steps.classify.resolved, 'turns': $count(transcript.messages) }" }
                  ]
                }
                """.formatted(slug, triggers, modelConfigId));
    }

    String fns() {
        return "/api/v1/environments/" + envId + "/functions";
    }

    UUID createViaTest(ObjectNode definition) throws Exception {
        JsonNode test = perform(post(fns() + "/test").with(as(member)).with(csrf()),
                Map.of("definition", definition, "transcriptId", conversationId.toString()), 200);
        assertThat(test.path("status").asText()).isEqualTo("SUCCEEDED");
        JsonNode created = perform(post(fns()).with(as(member)).with(csrf()),
                Map.of("definition", definition, "testRunId", test.path("testRunId").asText()), 201);
        return UUID.fromString(created.path("id").asText());
    }

    @Test
    void validate_testFirstCreate_get_change_delete() throws Exception {
        ObjectNode broken = definition("classify", null);
        ((ObjectNode) broken.withArray("steps").get(1)).put("then", "nowhere");
        ((ObjectNode) broken.withArray("steps").get(0)).put("modelConfig", UUID.randomUUID().toString());
        JsonNode validation = perform(post(fns() + "/validate").with(as(member)).with(csrf()), Map.of("definition", broken), 200);
        assertThat(validation.path("valid").asBoolean()).isFalse();
        assertThat(validation.path("errors").toString()).contains("steps[1].then").contains("steps[0].modelConfig");
        JsonNode invalidTest = perform(post(fns() + "/test").with(as(member)).with(csrf()), Map.of("definition", broken), 400);
        assertThat(invalidTest.path("errorCode").asText()).isEqualTo("INVALID_FUNCTION");
        assertThat(invalidTest.path("errors").isArray()).isTrue();

        ObjectNode def = definition("classify", null);
        assertThat(perform(post(fns() + "/validate").with(as(member)).with(csrf()), Map.of("definition", def), 200)
                .path("valid").asBoolean()).isTrue();

        // Test-first: no testRunId → 409 test_required.
        JsonNode untested = perform(post(fns()).with(as(member)).with(csrf()), Map.of("definition", def), 409);
        assertThat(untested.path("errorCode").asText()).isEqualTo("test_required");

        // A test is dry: set_state does not touch the transcript.
        JsonNode test = perform(post(fns() + "/test").with(as(member)).with(csrf()),
                Map.of("definition", def, "transcriptId", conversationId.toString()), 200);
        assertThat(test.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(test.path("testRunId").asText()).isNotBlank();
        assertThat(test.path("steps").get(2).path("status").asText()).isEqualTo("DRY");
        assertThat(test.path("steps").get(0).path("usage").path("inputTokens").asInt()).isEqualTo(42);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversation_state WHERE conversation_id = ? AND key = 'needs_followup'",
                Integer.class, conversationId)).isZero();
        // The test run belongs to exactly that definition.
        ObjectNode other = def.deepCopy().put("name", "Something else");
        perform(post(fns()).with(as(member)).with(csrf()),
                Map.of("definition", other, "testRunId", test.path("testRunId").asText()), 409);

        JsonNode created = perform(post(fns()).with(as(member)).with(csrf()),
                Map.of("definition", def, "testRunId", test.path("testRunId").asText()), 201);
        UUID functionId = UUID.fromString(created.path("id").asText());

        JsonNode list = perform(get(fns()).with(as(member)), null, 200);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("slug").asText()).isEqualTo("classify");
        assertThat(list.get(0).path("triggers").get(0).asText()).isEqualTo("transcript.ended");
        assertThat(list.get(0).path("stepCount").asInt()).isEqualTo(4);
        JsonNode dto = perform(get(fns() + "/" + functionId).with(as(member)), null, 200);
        assertThat(dto.path("filePath").asText()).isEqualTo("functions/classify/function.yaml");
        assertThat(dto.path("definition").path("steps")).hasSize(4);
        perform(get(fns() + "/" + functionId).with(as(outsider)), null, 404);
        perform(post(fns() + "/test").with(as(outsider)).with(csrf()), Map.of("definition", def), 404);

        // Duplicate slug.
        JsonNode dupTest = perform(post(fns() + "/test").with(as(member)).with(csrf()), Map.of("definition", def), 200);
        perform(post(fns()).with(as(member)).with(csrf()),
                Map.of("definition", def, "testRunId", dupTest.path("testRunId").asText()), 400);

        // Change: needs its own test; slug is immutable; baseCommitSha is the function.yaml blob sha of
        // the gitless virtual repository (the same version token as git).
        String createdBlob = dto.path("sourceBlobSha").asText();
        assertThat(createdBlob).isEqualTo(jdbc.queryForObject("SELECT blob_sha FROM environment_documents "
                + "WHERE environment_id = ? AND path = 'functions/classify/function.yaml'", String.class, envId));
        ObjectNode changed = def.deepCopy().put("description", "now with a description");
        perform(put(fns() + "/" + functionId + "/changes").with(as(member)).with(csrf()),
                Map.of("definition", changed, "testRunId", test.path("testRunId").asText(), "baseCommitSha", createdBlob), 409);
        JsonNode changedTest = perform(post(fns() + "/test").with(as(member)).with(csrf()), Map.of("definition", changed), 200);
        // A stale base is rejected like git's.
        perform(put(fns() + "/" + functionId + "/changes").with(as(member)).with(csrf()),
                Map.of("definition", changed, "testRunId", changedTest.path("testRunId").asText(), "baseCommitSha", "stale"), 409);
        JsonNode changedTestAgain = perform(post(fns() + "/test").with(as(member)).with(csrf()), Map.of("definition", changed), 200);
        JsonNode changeResult = perform(put(fns() + "/" + functionId + "/changes").with(as(member)).with(csrf()),
                Map.of("definition", changed, "testRunId", changedTestAgain.path("testRunId").asText(), "baseCommitSha", createdBlob), 200);
        assertThat(changeResult.path("sourceBlobSha").asText()).isNotBlank().isNotEqualTo(createdBlob);
        assertThat(perform(get(fns() + "/" + functionId).with(as(member)), null, 200).path("description").asText())
                .isEqualTo("now with a description");
        ObjectNode renamed = changed.deepCopy().put("slug", "renamed");
        JsonNode renamedTest = perform(post(fns() + "/test").with(as(member)).with(csrf()), Map.of("definition", renamed), 200);
        perform(put(fns() + "/" + functionId + "/changes").with(as(member)).with(csrf()),
                Map.of("definition", renamed, "testRunId", renamedTest.path("testRunId").asText(),
                        "baseCommitSha", changeResult.path("sourceBlobSha").asText()), 400);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action LIKE 'function.%'",
                Integer.class, functionId)).isEqualTo(2);
        perform(delete(fns() + "/" + functionId).with(as(member)).with(csrf()), null, 200);
        assertThat(perform(get(fns()).with(as(member)), null, 200)).isEmpty();
    }

    @Test
    void validate_anEmbeddingModelIsNotAChatModel_notNotFound() throws Exception {
        UUID embeddingId = UUID.randomUUID();
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, kind, params) VALUES "
                + "(?, ?, 'OPENAI_COMPATIBLE', 'nomic-embed-text', 'EMBEDDING', '{}'::jsonb)", embeddingId, projectId);
        ObjectNode def = definition("classify", null);
        ((ObjectNode) def.withArray("steps").get(0)).put("modelConfig", embeddingId.toString());

        JsonNode validation = perform(post(fns() + "/validate").with(as(member)).with(csrf()), Map.of("definition", def), 200);

        assertThat(validation.path("valid").asBoolean()).isFalse();
        JsonNode error = null;
        for (JsonNode e : validation.path("errors")) {
            if (e.path("path").asText().equals("steps[0].modelConfig")) {
                error = e;
            }
        }
        assertThat(error).isNotNull();
        assertThat(error.path("message").asText()).contains("is not a chat model").doesNotContain("not found");
    }

    @Test
    void manualRun_runsTheSteps_recordsTheRun_andIsScopedToTheOrg() throws Exception {
        UUID functionId = createViaTest(definition("classify", null));

        JsonNode run = perform(post(fns() + "/" + functionId + "/runs").with(as(member)).with(csrf()),
                Map.of("transcriptId", conversationId.toString(), "params", Map.of("language", "fr")), 200);
        assertThat(run.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(run.path("trigger").asText()).isEqualTo("manual");
        assertThat(run.path("params").path("language").asText()).isEqualTo("fr");
        assertThat(run.path("output").path("resolved").asBoolean()).isFalse();
        assertThat(run.path("output").path("turns").asInt()).isEqualTo(3);
        assertThat(run.path("steps")).hasSize(4);
        assertThat(run.path("steps").get(2).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(chatBodies.get(chatBodies.size() - 1)).contains("Language: fr").contains("User: message 0");
        // set_state really merged into the transcript (with a timeline row).
        assertThat(jdbc.queryForObject("SELECT value::text FROM conversation_state WHERE conversation_id = ? AND key = 'followup_reason'",
                String.class, conversationId)).isEqualTo("\"customer still waiting\"");

        UUID runId = UUID.fromString(run.path("id").asText());
        assertThat(perform(get("/api/v1/function-runs/" + runId).with(as(member)), null, 200).path("functionSlug").asText())
                .isEqualTo("classify");
        perform(get("/api/v1/function-runs/" + runId).with(as(outsider)), null, 404);
        assertThat(perform(get(fns() + "/" + functionId + "/runs").with(as(member)), null, 200)).hasSize(1);
        assertThat(perform(get("/api/v1/conversations/" + conversationId + "/function-runs").with(as(member)), null, 200))
                .hasSize(1);
        perform(get("/api/v1/conversations/" + conversationId + "/function-runs").with(as(outsider)), null, 404);
        assertThat(perform(get(fns()).with(as(member)), null, 200).get(0).path("lastRun").path("id").asText())
                .isEqualTo(runId.toString());

        // Bad params → 400 field params; a transcript of another environment → 404.
        JsonNode bad = perform(post(fns() + "/" + functionId + "/runs").with(as(member)).with(csrf()),
                Map.of("params", Map.of("language", 5)), 400);
        assertThat(bad.path("field").asText()).isEqualTo("params");
        perform(post(fns() + "/" + functionId + "/runs").with(as(member)).with(csrf()),
                Map.of("transcriptId", UUID.randomUUID().toString()), 404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'function.run'",
                Integer.class, functionId)).isEqualTo(1);
    }

    @Test
    void runtimeApi_runsBySlugOnTheKeysProjectOnly() throws Exception {
        createViaTest(definition("classify", null));
        String key = runtimeApiKeys.issue(projectId, "fn").plaintextValue();
        String otherProjectKey = runtimeApiKeys.issue(otherProject(), "other").plaintextValue();
        String path = "/state/transcript/" + conversationId + "/functions/classify/run";

        JsonNode run = perform(post(path).header("Authorization", key), Map.of("params", Map.of("language", "de")), 200);
        assertThat(run.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(run.path("triggeredBy").asText()).startsWith("runtime:");
        perform(post(path).header("Authorization", otherProjectKey), Map.of(), 404);
        perform(post("/state/transcript/" + conversationId + "/functions/nope/run").header("Authorization", key), Map.of(), 404);
        perform(post(path), Map.of(), 401);
    }

    @Test
    void endingAConversation_firesTranscriptEndedOnce_andGuardsSkip() throws Exception {
        UUID ranId = createViaTest(definition("classify", null));
        UUID skippedId = createViaTest(definition("long-only", "$count(transcript.messages) > 10"));

        JsonNode ended = perform(post("/api/v1/conversations/" + conversationId + "/end").with(as(member)).with(csrf()),
                Map.of("reason", "resolved"), 200);
        assertThat(ended.path("status").asText()).isEqualTo("ENDED");
        assertThat(jdbc.queryForObject("SELECT status FROM conversations WHERE id = ?", String.class, conversationId))
                .isEqualTo("ENDED");

        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline && jdbc.queryForObject(
                "SELECT count(*) FROM function_runs WHERE conversation_id = ? AND status <> 'RUNNING'",
                Integer.class, conversationId) < 2) {
            Thread.sleep(100);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM function_runs WHERE function_id = ? AND conversation_id = ?",
                String.class, ranId, conversationId)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT trigger FROM function_runs WHERE function_id = ?", String.class, ranId))
                .isEqualTo("transcript.ended");
        assertThat(jdbc.queryForObject("SELECT status FROM function_runs WHERE function_id = ? AND conversation_id = ?",
                String.class, skippedId, conversationId)).isEqualTo("SKIPPED");

        // Idempotent: ending again (or a second transcript.ended) never runs the functions again.
        assertThat(perform(post("/api/v1/conversations/" + conversationId + "/end").with(as(member)).with(csrf()), null, 200)
                .path("alreadyEnded").asBoolean()).isTrue();
        Thread.sleep(300);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM function_runs WHERE conversation_id = ?", Integer.class,
                conversationId)).isEqualTo(2);
        perform(post("/api/v1/conversations/" + conversationId + "/end").with(as(outsider)).with(csrf()), null, 404);

        // A manual run on the ended transcript still works.
        assertThat(perform(post(fns() + "/" + ranId + "/runs").with(as(member)).with(csrf()),
                Map.of("transcriptId", conversationId.toString()), 200).path("status").asText()).isEqualTo("SUCCEEDED");
    }

    UUID otherProject() {
        UUID orgId = jdbc.queryForObject("SELECT organization_id FROM projects WHERE id = ?", UUID.class, projectId);
        UUID other = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Other', ?)", other, orgId,
                "other-" + other.toString().substring(0, 8));
        return other;
    }
}
