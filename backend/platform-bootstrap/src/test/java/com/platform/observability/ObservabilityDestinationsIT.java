package com.platform.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import com.platform.langchain4j.observability.export.ObservabilityDestination;
import com.platform.langchain4j.observability.export.ProjectObservabilityPort;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Per-project observability destinations end to end: real Postgres, a JDK {@code HttpServer} OTLP
 * receiver on loopback (hence {@code platform.observability.allow-private-targets=true}; the strict
 * private-target rejection is covered by {@code ObservabilityDestinationServiceTest}). Covers CRUD,
 * the draft test and the save's test gate (409 {@code test_required}), header values never in any
 * response or audit row, MEMBER read-only, SSRF, the saved test span (2xx and a receiver 401, with
 * {@code lastTest}), the port's decrypted view, and delete.
 */
@Testcontainers
@SpringBootTest(properties = {"platform.observability.allow-private-targets=true"})
@AutoConfigureMockMvc
class ObservabilityDestinationsIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    record Received(String path, String contentType, String authorization, int bodyBytes) {
    }

    static final String SECRET = "test-fake-destination-header";
    static HttpServer receiver;
    static final List<Received> received = new CopyOnWriteArrayList<>();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProjectObservabilityPort port;

    PlatformUser owner;
    PlatformUser member;
    UUID projectId;
    UUID envId;

    @BeforeAll
    static void startReceiver() throws IOException {
        receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.setExecutor(Executors.newCachedThreadPool());
        receiver.createContext("/v1/traces", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            received.add(new Received(ex.getRequestURI().getPath(), ex.getRequestHeaders().getFirst("Content-Type"), auth, body.length));
            respond(ex, 200, "");
        });
        receiver.createContext("/unauthorized/v1/traces", ex -> {
            ex.getRequestBody().readAllBytes();
            // A receiver that reflects the credential back: it must never reach the API response.
            respond(ex, 401, "{\"error\":\"invalid api key " + ex.getRequestHeaders().getFirst("Authorization") + "\"}");
        });
        receiver.start();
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
    static void stopReceiver() {
        receiver.stop(0);
    }

    @BeforeEach
    void setUp() {
        received.clear();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("obs-owner-" + suffix, "obs-owner-" + suffix + "@acme.test", "Owner", "pw", true);
        member = users.createUser("obs-member-" + suffix, "obs-member-" + suffix + "@acme.test", "Member", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "obs-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);
        projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Support bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    String perform(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MvcResult result = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn();
        String content = result.getResponse().getContentAsString();
        assertThat(content).doesNotContain(SECRET);
        return content;
    }

    JsonNode json(MockHttpServletRequestBuilder request, Object body, int expectedStatus) throws Exception {
        String content = perform(request, body, expectedStatus);
        return content.isBlank() ? null : objectMapper.readTree(content);
    }

    String path() {
        return "/api/v1/projects/" + projectId + "/observability-destinations";
    }

    String receiverUrl(String path) {
        return "http://127.0.0.1:" + receiver.getAddress().getPort() + path;
    }

    static Map<String, Object> body(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void presets_listedForAnyMember() throws Exception {
        JsonNode presets = json(get("/api/v1/observability/presets").with(as(member)), null, 200);
        assertThat(presets).hasSize(7);
        JsonNode braintrust = presets.get(0);
        assertThat(braintrust.path("id").asText()).isEqualTo("braintrust");
        assertThat(braintrust.path("defaultEndpoint").asText()).isEqualTo("https://api.braintrust.dev/otel/v1/traces");
        assertThat(braintrust.path("defaultProtocol").asText()).isEqualTo("http/protobuf");
        assertThat(braintrust.path("headers").get(0).path("name").asText()).isEqualTo("Authorization");
        assertThat(braintrust.path("headers").get(0).has("required")).isTrue();
        assertThat(braintrust.path("tagline").asText()).isNotBlank();
        assertThat(braintrust.path("fields").get(0).path("key").asText()).isEqualTo("apiKey");
        assertThat(braintrust.path("fields").get(0).path("kind").asText()).isEqualTo("secret");
        assertThat(braintrust.path("fields").get(1).path("options").get(0).path("value").asText()).isEqualTo("project_name");
        assertThat(braintrust.path("regions")).isEmpty();
        assertThat(braintrust.path("freeHeaders").asBoolean()).isFalse();
        JsonNode langfuse = presets.get(3);
        assertThat(langfuse.path("regions").get(0).path("id").asText()).isEqualTo("eu");
        assertThat(presets.get(6).path("freeHeaders").asBoolean()).isTrue();
    }

    String draftTest(Map<String, Object> body) throws Exception {
        JsonNode r = json(post(path() + "/test").with(as(owner)).with(csrf()), body, 200);
        assertThat(r.path("ok").asBoolean()).as(r.toString()).isTrue();
        return r.path("testRunId").asText();
    }

    static Map<String, Object> with(Map<String, Object> body, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(body);
        m.putAll(body(kv));
        return m;
    }

    @Test
    void draftTest_ok401Blocked_andTheTestGate() throws Exception {
        Map<String, Object> langfuse = body("name", "LF", "preset", "langfuse", "endpoint", receiverUrl("/v1/traces"),
                "fields", Map.of("publicKey", "pk-lf-1", "secretKey", SECRET));
        // MEMBER can't test.
        perform(post(path() + "/test").with(as(member)).with(csrf()), langfuse, 403);

        JsonNode ok = json(post(path() + "/test").with(as(owner)).with(csrf()), langfuse, 200);
        assertThat(ok.path("ok").asBoolean()).as(ok.toString()).isTrue();
        assertThat(ok.path("httpStatus").asInt()).isEqualTo(200);
        assertThat(ok.path("testRunId").asText()).isNotBlank();
        assertThat(ok.path("details").path("kind").asText()).isEqualTo("ok");
        assertThat(ok.path("details").path("traceId").asText()).matches("[0-9a-f]{32}");
        assertThat(ok.path("details").path("spanName").asText()).isEqualTo("platform.test_span");
        assertThat(ok.path("details").path("lookIn").path("text").asText()).isEqualTo("Open Langfuse → your project → Tracing");
        assertThat(received).hasSize(1);
        assertThat(received.get(0).authorization()).isEqualTo("Basic " + java.util.Base64.getEncoder()
                .encodeToString(("pk-lf-1:" + SECRET).getBytes(StandardCharsets.UTF_8)));

        // Saving needs that run: none, or one for a different payload → 409 test_required.
        assertThat(json(post(path()).with(as(owner)).with(csrf()), langfuse, 409).path("errorCode").asText()).isEqualTo("test_required");
        Map<String, Object> other = with(langfuse, "fields", Map.of("publicKey", "pk-lf-2", "secretKey", SECRET));
        perform(post(path()).with(as(owner)).with(csrf()), with(other, "testRunId", ok.path("testRunId").asText()), 409);
        JsonNode created = json(post(path()).with(as(owner)).with(csrf()), with(langfuse, "testRunId", ok.path("testRunId").asText()), 201);
        assertThat(created.path("lastTest").path("status").asText()).isEqualTo("PASSED");
        assertThat(created.path("fields").path("publicKey").asText()).isEqualTo("pk-lf-1");
        assertThat(created.path("secretFieldsSet").get(0).asText()).isEqualTo("secretKey");
        assertThat(created.path("environmentIds")).isEmpty();

        // A receiver 401 is kind=unauthorized and never echoes the secret (perform() asserts that).
        JsonNode denied = json(post(path() + "/test").with(as(owner)).with(csrf()),
                with(langfuse, "endpoint", receiverUrl("/unauthorized/v1/traces")), 200);
        assertThat(denied.path("ok").asBoolean()).isFalse();
        assertThat(denied.path("httpStatus").asInt()).isEqualTo(401);
        assertThat(denied.path("details").path("kind").asText()).isEqualTo("unauthorized");
        assertThat(denied.path("details").path("hint").asText()).contains("public/secret key pair");
        assertThat(denied.path("message").asText()).startsWith("HTTP 401");
        // ... and its run can't unlock a save.
        perform(post(path()).with(as(owner)).with(csrf()), with(langfuse, "name", "LF2", "endpoint",
                receiverUrl("/unauthorized/v1/traces"), "testRunId", denied.path("testRunId").asText()), 409);

        // Validation is a 400 like a save: SSRF (metadata), missing fields, unknown environment.
        assertThat(json(post(path() + "/test").with(as(owner)).with(csrf()),
                with(langfuse, "endpoint", "http://169.254.169.254/v1/traces"), 400).path("field").asText()).isEqualTo("endpoint");
        assertThat(json(post(path() + "/test").with(as(owner)).with(csrf()),
                with(langfuse, "fields", Map.of("publicKey", "pk")), 400).path("field").asText()).isEqualTo("fields.secretKey");
        assertThat(json(post(path() + "/test").with(as(owner)).with(csrf()),
                with(langfuse, "environmentIds", List.of(UUID.randomUUID())), 400).path("field").asText()).isEqualTo("environmentIds");

        // Manage mode: destinationId fills the stored secret; a publicKey-only change reuses it.
        String id = created.path("id").asText();
        received.clear();
        Map<String, Object> pkOnly = body("fields", Map.of("publicKey", "pk-lf-9"));
        String run = draftTest(with(pkOnly, "destinationId", id));
        assertThat(received.get(0).authorization()).isEqualTo("Basic " + java.util.Base64.getEncoder()
                .encodeToString(("pk-lf-9:" + SECRET).getBytes(StandardCharsets.UTF_8)));
        perform(put(path() + "/" + id).with(as(owner)).with(csrf()), pkOnly, 409);
        assertThat(json(put(path() + "/" + id).with(as(owner)).with(csrf()), with(pkOnly, "testRunId", run), 200)
                .path("fields").path("publicKey").asText()).isEqualTo("pk-lf-9");
        // Quick actions need no test; environments are restricted and reach the port.
        JsonNode restricted = json(put(path() + "/" + id).with(as(owner)).with(csrf()),
                body("captureContent", false, "environmentIds", List.of(envId)), 200);
        assertThat(restricted.path("environmentIds").get(0).asText()).isEqualTo(envId.toString());
        assertThat(port.enabledDestinations(projectId).get(0).environmentIds()).containsExactly(envId);
    }

    @Test
    void crud_headersWriteOnly_memberReadOnly_ssrf_testSpan_delete() throws Exception {
        // MEMBER can't write; SSRF and validation are 400 with a field.
        perform(post(path()).with(as(member)).with(csrf()), body("name", "x", "preset", "otlp"), 403);
        assertThat(json(post(path()).with(as(owner)).with(csrf()),
                body("name", "x", "preset", "otlp", "endpoint", "http://169.254.169.254/latest/meta-data"), 400)
                .path("field").asText()).isEqualTo("endpoint");
        assertThat(json(post(path()).with(as(owner)).with(csrf()), body("name", "x", "preset", "nope"), 400)
                .path("field").asText()).isEqualTo("preset");
        assertThat(json(post(path()).with(as(owner)).with(csrf()), body("name", "x", "preset", "langfuse", "protocol", "grpc"), 400)
                .path("field").asText()).isEqualTo("protocol");

        // Create (after a passing draft test of the same body; raw headers are accepted for presets too).
        Map<String, Object> phoenix = body(
                "name", "Phoenix local", "preset", "phoenix", "endpoint", receiverUrl("/v1/traces"),
                "headers", Map.of("Authorization", "Bearer " + SECRET, "X-Extra", "extra-value-1"));
        String run = draftTest(phoenix);
        received.clear();
        JsonNode created = json(post(path()).with(as(owner)).with(csrf()), with(phoenix, "testRunId", run), 201);
        String id = created.path("id").asText();
        assertThat(created.path("projectId").asText()).isEqualTo(projectId.toString());
        assertThat(created.path("preset").asText()).isEqualTo("phoenix");
        assertThat(created.path("protocol").asText()).isEqualTo("http/protobuf");
        assertThat(created.path("enabled").asBoolean()).isTrue();
        assertThat(created.path("captureContent").asBoolean()).isTrue();
        assertThat(created.path("headers").toString()).contains("\"name\":\"Authorization\"", "\"set\":true");
        assertThat(created.toString()).doesNotContain("extra-value-1");
        assertThat(created.path("secretFieldsSet").get(0).asText()).isEqualTo("apiKey");
        assertThat(jdbc.queryForObject("SELECT headers::text FROM observability_destinations WHERE id = ?::uuid", String.class, id))
                .doesNotContain(SECRET);

        // Duplicate name.
        assertThat(json(post(path()).with(as(owner)).with(csrf()), body("name", "Phoenix local", "preset", "otlp",
                "endpoint", receiverUrl("/v1/traces")), 400).path("field").asText()).isEqualTo("name");

        // MEMBER reads (list + get).
        JsonNode list = json(get(path()).with(as(member)), null, 200);
        assertThat(list).hasSize(1);
        assertThat(json(get(path() + "/" + id).with(as(member)), null, 200).path("name").asText()).isEqualTo("Phoenix local");
        perform(put(path() + "/" + id).with(as(member)).with(csrf()), body("enabled", false), 403);
        perform(post(path() + "/" + id + "/test").with(as(member)).with(csrf()), null, 403);
        perform(delete(path() + "/" + id).with(as(member)).with(csrf()), null, 403);

        // The port's decrypted view (what the router exports with).
        List<ObservabilityDestination> enabled = port.enabledDestinations(projectId);
        assertThat(enabled).hasSize(1);
        assertThat(enabled.get(0).headers()).containsEntry("Authorization", "Bearer " + SECRET);
        assertThat(enabled.get(0).resourceAttributes()).containsEntry("openinference.project.name", "Support bot");
        assertThat(port.projectIdForEnvironment(envId)).contains(projectId);
        assertThat(port.anyEnabledDestinations()).isTrue();

        // Update: disabling needs no test; dropping X-Extra changes the connection, so it does.
        Map<String, Object> headerPatch = new LinkedHashMap<>();
        headerPatch.put("X-Extra", "");
        assertThat(json(put(path() + "/" + id).with(as(owner)).with(csrf()), body("headers", headerPatch), 409)
                .path("errorCode").asText()).isEqualTo("test_required");
        json(put(path() + "/" + id).with(as(owner)).with(csrf()), body("enabled", false, "captureContent", false), 200);
        String patchRun = draftTest(body("destinationId", id, "headers", headerPatch));
        received.clear();
        JsonNode updated = json(put(path() + "/" + id).with(as(owner)).with(csrf()),
                body("headers", headerPatch, "testRunId", patchRun), 200);
        assertThat(updated.path("enabled").asBoolean()).isFalse();
        assertThat(updated.path("captureContent").asBoolean()).isFalse();
        assertThat(updated.path("headers")).hasSize(1);
        assertThat(updated.path("headers").get(0).path("name").asText()).isEqualTo("Authorization");
        assertThat(port.enabledDestinations(projectId)).isEmpty();
        assertThat(json(put(path() + "/" + id).with(as(owner)).with(csrf()),
                body("endpoint", "http://169.254.169.254/v1/traces"), 400).path("field").asText()).isEqualTo("endpoint");

        // Test span works for a disabled destination and reaches the receiver with the headers.
        JsonNode ok = json(post(path() + "/" + id + "/test").with(as(owner)).with(csrf()), null, 200);
        assertThat(ok.path("ok").asBoolean()).as(ok.toString()).isTrue();
        assertThat(ok.path("httpStatus").asInt()).isEqualTo(200);
        assertThat(ok.path("message").asText()).startsWith("HTTP 200");
        assertThat(ok.has("latencyMs")).isTrue();
        assertThat(ok.get("testRunId").isNull()).isTrue();
        assertThat(ok.path("details").path("kind").asText()).isEqualTo("ok");
        assertThat(ok.path("details").path("lookIn").path("text").asText()).isEqualTo("Open Phoenix → project Support bot → Traces");
        assertThat(json(get(path() + "/" + id).with(as(member)), null, 200).path("lastTest").path("httpStatus").asInt()).isEqualTo(200);
        assertThat(received).hasSize(1);
        assertThat(received.get(0).contentType()).isEqualTo("application/x-protobuf");
        assertThat(received.get(0).authorization()).isEqualTo("Bearer " + SECRET);
        assertThat(received.get(0).bodyBytes()).isPositive();

        // A receiver 401 is reported as a failed test with its status (and never echoes the credential).
        // (A failing endpoint can't be saved through the API any more, so move the row directly.)
        jdbc.update("UPDATE observability_destinations SET endpoint = ? WHERE id = ?::uuid", receiverUrl("/unauthorized/v1/traces"), id);
        JsonNode unauthorized = json(post(path() + "/" + id + "/test").with(as(owner)).with(csrf()), null, 200);
        assertThat(unauthorized.path("ok").asBoolean()).isFalse();
        assertThat(unauthorized.path("httpStatus").asInt()).isEqualTo(401);
        assertThat(unauthorized.path("details").path("kind").asText()).isEqualTo("unauthorized");
        assertThat(unauthorized.path("message").asText()).startsWith("HTTP 401").contains("invalid api key");
        JsonNode lastTest = json(get(path() + "/" + id).with(as(member)), null, 200).path("lastTest");
        assertThat(lastTest.path("status").asText()).isEqualTo("FAILED");
        assertThat(lastTest.path("httpStatus").asInt()).isEqualTo(401);

        // Audit rows carry the org id and never a header value.
        List<String> actions = jdbc.queryForList("SELECT action FROM audit_log WHERE entity_id = ?::uuid ORDER BY occurred_at", String.class, id);
        assertThat(actions).contains("observability.destination.create", "observability.destination.update", "observability.destination.test");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id = ?::uuid AND organization_id IS NOT NULL",
                Integer.class, id)).isEqualTo(actions.size());
        assertThat(jdbc.queryForList("SELECT coalesce(before::text, '') || coalesce(after::text, '') FROM audit_log "
                + "WHERE entity_id = ?::uuid", String.class, id)).noneMatch(s -> s.contains(SECRET));

        // Delete.
        perform(delete(path() + "/" + id).with(as(owner)).with(csrf()), null, 204);
        perform(get(path() + "/" + id).with(as(member)), null, 404);
        assertThat(json(get(path()).with(as(member)), null, 200)).isEmpty();
    }
}
