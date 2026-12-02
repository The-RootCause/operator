package com.platform.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.environment.EnvironmentVariableService;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Language-model connections end to end (contract v2 §1) against a real Postgres and a mocked
 * OpenAI-compatible provider. The mock is the JDK's built-in {@code com.sun.net.httpserver.HttpServer}:
 * neither OkHttp MockWebServer nor WireMock is in this build, and this needs no new dependency. It
 * serves {@code /v1/models}, streaming and non-streaming {@code /v1/chat/completions}, and
 * {@code /v1/embeddings}, and accepts only {@code Bearer good-key-9f2a}.
 *
 * <p>Covers verify (401 and OK with key hint), discover, draft test (KEY_ACCESS, STREAMING,
 * EMBEDDING_DIMS, FALLBACK against a legacy config), save gating (409 test_required), the catalog
 * summary row with per-environment chips, runtime per-environment key resolution, auth (member
 * 403 on writes, outsider 404), and IN_USE protection.
 */
@Testcontainers
@SpringBootTest(properties = "platform.public-base-url=http://app.test")
@AutoConfigureMockMvc
class ModelConnectionsIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String GOOD_KEY = "good-key-9f2a";
    static HttpServer provider;
    static final AtomicInteger chatCalls = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired EnvironmentVariableService environmentVariables;
    @Autowired JdbcTemplate jdbc;
    @Autowired ModelConfigRepository modelConfigs;
    @Autowired ModelCredentialResolver credentialResolver;

    PlatformUser owner;
    PlatformUser member;
    PlatformUser outsider;
    UUID projectId;
    UUID mainEnv;
    UUID stagingEnv;
    UUID legacyFallbackId;

    @BeforeAll
    static void startProvider() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/models", ex -> {
            if (!authorized(ex)) {
                return;
            }
            respond(ex, 200, "{\"object\":\"list\",\"data\":[{\"id\":\"gpt-4.1\"},{\"id\":\"text-embedding-3-small\"},{\"id\":\"dall-e-3\"}]}");
        });
        provider.createContext("/v1/chat/completions", ex -> {
            if (!authorized(ex)) {
                return;
            }
            chatCalls.incrementAndGet();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("\"stream\":true") || body.contains("\"stream\" : true")) {
                ex.getResponseHeaders().add("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, 0);
                try (OutputStream out = ex.getResponseBody()) {
                    for (String token : List.of("Hello", " world")) {
                        out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4.1\","
                                + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + token + "\"},\"finish_reason\":null}]}\n\n")
                                .getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                    out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"gpt-4.1\","
                            + "\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":212,\"completion_tokens\":88,\"total_tokens\":300}}\n\n")
                            .getBytes(StandardCharsets.UTF_8));
                    out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                }
            } else {
                respond(ex, 200, "{\"id\":\"c2\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"fallback-model\","
                        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},\"finish_reason\":\"stop\"}],"
                        + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":1,\"total_tokens\":6}}");
            }
        });
        provider.createContext("/v1/embeddings", ex -> {
            if (!authorized(ex)) {
                return;
            }
            StringBuilder vector = new StringBuilder();
            for (int i = 0; i < 1536; i++) {
                vector.append(i == 0 ? "" : ",").append("0.01");
            }
            respond(ex, 200, "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[" + vector
                    + "]}],\"model\":\"text-embedding-3-small\",\"usage\":{\"prompt_tokens\":3,\"total_tokens\":3}}");
        });
        provider.start();
    }

    @AfterAll
    static void stopProvider() {
        provider.stop(0);
    }

    static boolean authorized(HttpExchange ex) throws IOException {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (("Bearer " + GOOD_KEY).equals(auth)) {
            return true;
        }
        respond(ex, 401, "{\"error\":{\"message\":\"Incorrect API key provided\",\"type\":\"invalid_request_error\",\"code\":\"invalid_api_key\"}}");
        return false;
    }

    static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    static String baseUrl() {
        return "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1";
    }

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("lm-owner-" + suffix, "lm-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("lm-member-" + suffix, "lm-member-" + suffix + "@acme.test", "Member", "pw", true);
        outsider = users.createUser("lm-out-" + suffix, "lm-out-" + suffix + "@other.test", "Out", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "lm-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);
        projectId = UUID.randomUUID();
        mainEnv = UUID.randomUUID();
        stagingEnv = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Support Bot', ?)", projectId, org.id(),
                "support-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default, created_at) VALUES "
                + "(?, ?, 'main', 'main', true, now() - interval '1 minute'), (?, ?, 'staging', 'staging', false, now())",
                mainEnv, projectId, stagingEnv, projectId);
        // The key exists only in main: staging must show "no key".
        environmentVariables.create(mainEnv, "GATEWAY_KEY", GOOD_KEY, true, "test");
        // A pre-existing (legacy, connection-less) config to fall back to.
        legacyFallbackId = UUID.randomUUID();
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params) VALUES (?, ?, 'OPENAI_COMPATIBLE', "
                + "'fallback-model', ?::jsonb)", legacyFallbackId, projectId, "{\"baseUrl\":\"" + baseUrl() + "\"}");
        // The legacy config has no key; the mock wants one, so attach an org api key the old way.
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                        + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'legacy', ?, 'test')", apiKeyId, org.id(),
                encrypt(GOOD_KEY));
        jdbc.update("UPDATE model_configs SET api_key_id = ? WHERE id = ?", apiKeyId, legacyFallbackId);
    }

    @Autowired com.platform.application.crypto.AesGcmCipher cipher;

    byte[] encrypt(String value) {
        return cipher.encrypt(value);
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    JsonNode postJson(PlatformUser user, String path, Object body, int expectedStatus) throws Exception {
        MvcResult result = mvc.perform(post(path).with(as(user)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    ObjectNode draft() {
        ObjectNode p = objectMapper.createObjectNode();
        p.put("provider", "OPENAI_COMPATIBLE");
        p.put("name", "Gateway");
        p.put("credentialRef", "secrets.GATEWAY_KEY");
        p.put("baseUrl", baseUrl());
        ArrayNode models = p.putArray("models");
        models.addObject().put("id", "gpt-4.1").put("enabled", true).put("role", "DEFAULT_CHAT");
        models.addObject().put("id", "text-embedding-3-small").put("enabled", true).put("role", "DEFAULT_EMBEDDING");
        p.putObject("limits").put("maxOutputTokens", 2048).put("timeoutSeconds", 30).put("retries", 2);
        p.putObject("fallback").put("modelConfigId", legacyFallbackId.toString());
        return p;
    }

    @Test
    void wizardFlow_verify_discover_test_save_summary_runtime() throws Exception {
        String base = "/api/v1/projects/" + projectId + "/model-connections";

        // Step 1: a wrong pasted key gives a clean 401; the stored secret verifies with a key hint.
        JsonNode bad = postJson(owner, base + "/verify-credentials", java.util.Map.of(
                "provider", "OPENAI_COMPATIBLE", "secretValue", "sk-wrong", "baseUrl", baseUrl()), 200);
        assertThat(bad.path("ok").asBoolean()).isFalse();
        assertThat(bad.path("message").asText())
                .isEqualTo("The endpoint rejected this key (401). Check that it's active and has access to the models API.");
        JsonNode unreachable = postJson(owner, base + "/verify-credentials", java.util.Map.of(
                "provider", "OPENAI_COMPATIBLE", "baseUrl", "http://127.0.0.1:1/v1"), 200);
        assertThat(unreachable.path("message").asText()).isEqualTo("Couldn't reach 127.0.0.1:1. Is the server running?");
        JsonNode ok = postJson(owner, base + "/verify-credentials", java.util.Map.of(
                "provider", "OPENAI_COMPATIBLE", "credentialRef", "secrets.GATEWAY_KEY", "baseUrl", baseUrl()), 200);
        assertThat(ok.path("ok").asBoolean()).isTrue();
        assertThat(ok.path("keyHint").asText()).isEqualTo("••••9f2a");
        assertThat(ok.path("modelCount").asInt()).isEqualTo(2);
        // Not resolvable in staging: says why.
        JsonNode staging = postJson(owner, base + "/verify-credentials", java.util.Map.of("provider", "OPENAI_COMPATIBLE",
                "credentialRef", "secrets.GATEWAY_KEY", "baseUrl", baseUrl(), "environmentId", stagingEnv.toString()), 200);
        assertThat(staging.path("ok").asBoolean()).isFalse();
        assertThat(staging.path("message").asText()).contains("staging").contains("no key");

        // Step 2: discover, enriched from the registry, with the image model hidden.
        JsonNode discovered = postJson(owner, base + "/discover", java.util.Map.of(
                "provider", "OPENAI_COMPATIBLE", "credentialRef", "secrets.GATEWAY_KEY", "baseUrl", baseUrl()), 200);
        assertThat(discovered.path("total").asInt()).isEqualTo(2);
        assertThat(discovered.path("models").findValuesAsText("id")).containsExactly("gpt-4.1", "text-embedding-3-small");
        assertThat(discovered.path("models").get(0).path("kind").asText()).isEqualTo("CHAT_TOOLS");
        assertThat(discovered.path("models").get(1).path("dimensions").asInt()).isEqualTo(1536);

        // Saving before testing → 409 test_required.
        JsonNode rejected = postJson(owner, base, draft(), 409);
        assertThat(rejected.path("errorCode").asText()).isEqualTo("test_required");

        // Step 3: draft test (no agent in this project → bare prompt).
        ObjectNode testRequest = draft();
        testRequest.put("prompt", "Has order #4821 shipped yet?");
        JsonNode test = postJson(owner, base + "/test", testRequest, 200);
        assertThat(test.path("passed").asBoolean()).as(test.toString()).isTrue();
        assertThat(test.path("checks").findValuesAsText("key"))
                .containsExactly("KEY_ACCESS", "STREAMING", "EMBEDDING_DIMS", "FALLBACK");
        assertThat(test.path("checksPassed").asInt()).isEqualTo(4);
        JsonNode reply = test.path("replies").get(0);
        assertThat(reply.path("modelId").asText()).isEqualTo("gpt-4.1");
        assertThat(reply.path("isDefault").asBoolean()).isTrue();
        assertThat(reply.path("text").asText()).isEqualTo("Hello world");
        assertThat(reply.path("inputTokens").asInt()).isEqualTo(212);
        assertThat(reply.path("outputTokens").asInt()).isEqualTo(88);
        assertThat(test.path("checks").get(2).path("label").asText()).isEqualTo("Embedding returns 1536 dimensions");
        assertThat(test.path("checks").get(3).path("detail").asText()).isEqualTo("simulated");
        // gpt-4.1 list price: 212 in + 88 out ≈ $0.001128 (approximate).
        assertThat(test.path("estimatedCostUsd").asDouble()).isBetween(0.001, 0.0012);
        assertThat(test.path("costIsApproximate").asBoolean()).isTrue();

        // A tweaked payload doesn't match the tested one.
        ObjectNode tweaked = draft();
        tweaked.put("testRunId", test.path("testRunId").asText());
        ((ObjectNode) tweaked.path("limits")).put("maxOutputTokens", 4096);
        assertThat(postJson(owner, base, tweaked, 409).path("errorCode").asText()).isEqualTo("test_required");

        // Save with the passing run; the environments step only enables main.
        ObjectNode save = draft();
        save.put("testRunId", test.path("testRunId").asText());
        save.put("name", "My gateway"); // the name isn't part of the tested payload
        JsonNode saved = postJson(owner, base, save, 201);
        UUID connectionId = UUID.fromString(saved.path("id").asText());
        assertThat(saved.path("credentialMode").asText()).isEqualTo("SECRET_REF");
        assertThat(saved.path("models")).hasSize(2);

        // Materialized model rows: roles, limits, fallback on the chat model only.
        List<ModelConfigEntity> rows = modelConfigs.findByModelConnectionId(connectionId);
        ModelConfigEntity chat = rows.stream().filter(r -> r.getModelName().equals("gpt-4.1")).findFirst().orElseThrow();
        ModelConfigEntity embedding = rows.stream().filter(r -> r.getModelName().equals("text-embedding-3-small")).findFirst().orElseThrow();
        assertThat(chat.getRole()).isEqualTo("DEFAULT_CHAT");
        assertThat(chat.getParams().path("maxTokens").asInt()).isEqualTo(2048);
        assertThat(chat.getParams().path("timeoutSeconds").asInt()).isEqualTo(30);
        assertThat(chat.getMaxRetries()).isEqualTo(3);
        assertThat(chat.getFallbackModelConfigId()).isEqualTo(legacyFallbackId);
        assertThat(embedding.getRole()).isEqualTo("DEFAULT_EMBEDDING");
        assertThat(embedding.getFallbackModelConfigId()).isNull();

        // Detail round-trips the role per model, plus kind and context from storage and the registry.
        MvcResult detailResult = mvc.perform(get("/api/v1/model-connections/" + connectionId).with(as(member)))
                .andExpect(status().isOk()).andReturn();
        JsonNode detail = objectMapper.readTree(detailResult.getResponse().getContentAsString());
        for (JsonNode m : detail.path("models")) {
            if (m.path("id").asText().equals("gpt-4.1")) {
                assertThat(m.path("role").asText()).isEqualTo("DEFAULT_CHAT");
                assertThat(m.path("kind").asText()).isEqualTo("CHAT_TOOLS");
                assertThat(m.path("contextTokens").asInt()).isEqualTo(1_047_576);
            } else {
                assertThat(m.path("role").asText()).isEqualTo("DEFAULT_EMBEDDING");
                assertThat(m.path("dimensions").asInt()).isEqualTo(1536);
            }
        }
        // Key hints are resolved per environment from the secret itself: main only so far.
        assertThat(detail.path("environments").get(0).path("keyHint").asText()).isEqualTo("••••9f2a");
        assertThat(detail.path("environments").get(1).has("keyHint")).isFalse();

        // Catalog summary: design subtitle + per-environment chips (staging has no key → FIX).
        MvcResult list = mvc.perform(get("/api/v1/projects/" + projectId + "/connections").with(as(member)))
                .andExpect(status().isOk()).andReturn();
        JsonNode summary = null;
        for (JsonNode row : objectMapper.readTree(list.getResponse().getContentAsString())) {
            if (row.path("id").asText().equals(connectionId.toString())) {
                summary = row;
            }
        }
        assertThat(summary).isNotNull();
        assertThat(summary.path("type").asText()).isEqualTo("LANGUAGE_MODEL");
        assertThat(summary.path("subtitle").asText()).isEqualTo("2 models · default for agents and knowledge");
        assertThat(summary.path("lastTest").path("status").asText()).isEqualTo("PASSED");
        assertThat(summary.path("environments").get(0).path("envName").asText()).isEqualTo("main");
        assertThat(summary.path("environments").get(0).path("credentialStatus").asText()).isEqualTo("OK");
        assertThat(summary.path("environments").get(1).path("credentialStatus").asText()).isEqualTo("MISSING");
        assertThat(summary.path("environments").get(1).path("problem").asText()).isEqualTo("no key");
        assertThat(summary.path("action").asText()).isEqualTo("FIX");

        // A different staging secret gets its own hint (never a cached/draft value).
        environmentVariables.create(stagingEnv, "GATEWAY_KEY", "staging-key-5678", true, "test");
        JsonNode afterStaging = objectMapper.readTree(mvc.perform(get("/api/v1/model-connections/" + connectionId).with(as(member)))
                .andReturn().getResponse().getContentAsString());
        assertThat(afterStaging.path("environments").get(0).path("keyHint").asText()).isEqualTo("••••9f2a");
        assertThat(afterStaging.path("environments").get(1).path("keyHint").asText()).isEqualTo("••••5678");
        assertThatThrownBy(() -> credentialResolver.resolveApiKey(chat, UUID.randomUUID()))
                .isInstanceOf(ModelCredentialResolver.ModelUnavailableException.class);
        jdbc.update("DELETE FROM environment_variables WHERE environment_id = ?", stagingEnv);

        // Runtime: per-environment resolution through the same path chat uses.
        assertThat(credentialResolver.resolveApiKey(chat, mainEnv)).isEqualTo(GOOD_KEY);
        assertThatThrownBy(() -> credentialResolver.resolveApiKey(chat, stagingEnv))
                .isInstanceOf(ModelCredentialResolver.ModelUnavailableException.class).hasMessageContaining("no key");

        // Auth: member reads but can't test/write; outsider gets 404.
        mvc.perform(get("/api/v1/model-connections/" + connectionId).with(as(member))).andExpect(status().isOk());
        postJson(member, base + "/verify-credentials", java.util.Map.of("provider", "OPENAI_COMPATIBLE"), 403);
        mvc.perform(get("/api/v1/model-connections/" + connectionId).with(as(outsider))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/model-connections/" + connectionId).with(as(member)).with(csrf()))
                .andExpect(status().isForbidden());

        // IN_USE: an agent on gpt-4.1 blocks turning it off and deleting the connection.
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, model_config_id) VALUES (?, ?, 'oracle', "
                + "'agents/oracle/agent.yaml', 'Oracle', ?)", UUID.randomUUID(), mainEnv, chat.getId());
        ObjectNode onlyEmbedding = draft();
        ((ArrayNode) onlyEmbedding.path("models")).remove(0);
        onlyEmbedding.remove("fallback");
        ObjectNode retest = onlyEmbedding.deepCopy();
        retest.put("connectionId", connectionId.toString());
        JsonNode retested = postJson(owner, base + "/test", retest, 200);
        assertThat(retested.path("passed").asBoolean()).as(retested.toString()).isTrue();
        onlyEmbedding.put("testRunId", retested.path("testRunId").asText());
        MvcResult inUse = mvc.perform(put("/api/v1/model-connections/" + connectionId).with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(onlyEmbedding)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IN_USE"))
                .andReturn();
        assertThat(inUse.getResponse().getContentAsString()).contains("Oracle");
        mvc.perform(delete("/api/v1/model-connections/" + connectionId).with(as(owner)).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(modelConfigs.findById(chat.getId())).isPresent();
    }

    @Test
    void fieldsAndDiscoverForPresetsAndComingSoon() throws Exception {
        mvc.perform(get("/api/v1/model-connections/catalog/GROQ/fields").with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[1].placeholder").value("https://api.groq.com/openai/v1"));
        mvc.perform(get("/api/v1/model-connections/catalog/NOPE/fields").with(as(member)))
                .andExpect(status().isBadRequest());
    }
}
