package com.platform.observability;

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
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real chat turn → real OTLP/HTTP export → in-process receiver decoding the protobuf
 * {@code ExportTraceServiceRequest}. The turn: the "oracle" agent (instructions embed a secret via
 * {@code {{vars.API_TOKEN}}}) delegates to "billing", which calls an HTTP tool whose upstream echoes
 * the secret back. Asserts OpenInference keys, one trace with the expected nesting, session.id on
 * every span, the export header, and that the secret never appears in any exported byte.
 */
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class OtlpTraceExportIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final String SECRET = "test-fake-trace-secret-value";
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<byte[]> otlpBodies = new CopyOnWriteArrayList<>();
    static final List<String> otlpAuth = new CopyOnWriteArrayList<>();
    static final HttpServer receiver;
    static final HttpServer model;
    static final HttpServer upstream;

    static {
        try {
            receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            receiver.setExecutor(Executors.newCachedThreadPool());
            receiver.createContext("/v1/traces", ex -> {
                otlpBodies.add(ex.getRequestBody().readAllBytes());
                otlpAuth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization"))
                        + "|" + ex.getRequestHeaders().getFirst("Content-Type"));
                respond(ex, 200, "application/x-protobuf", new byte[0]);
            });
            receiver.start();

            upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            upstream.createContext("/invoice", ex -> respond(ex, 200, "application/json",
                    ("{\"amount\":\"42 CHF\",\"echo\":\"" + ex.getRequestHeaders().getFirst("Authorization") + "\"}")
                            .getBytes(StandardCharsets.UTF_8)));
            upstream.start();

            model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            model.setExecutor(Executors.newCachedThreadPool());
            model.createContext("/v1/chat/completions", OtlpTraceExportIT::chat);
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
        registry.add("platform.observability.exporters[0].headers", () -> "Authorization=Bearer it-key");
    }

    @AfterAll
    static void stop() {
        receiver.stop(0);
        model.stop(0);
        upstream.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesGcmCipher cipher;
    @Autowired OpenTelemetrySdk sdk;

    /** Mock OpenAI-compatible streaming model: oracle delegates, billing calls the HTTP tool. */
    static void chat(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        boolean toolResult = body.replaceAll("\\s", "").contains("\"role\":\"tool\"");
        boolean billing = body.contains("You are billing");
        List<String> chunks = new ArrayList<>();
        if (!toolResult && billing) {
            chunks.add(toolCall("call_b1", "lookup_invoice", "{\"month\":\"2026-11\"}"));
        } else if (!toolResult) {
            chunks.add(toolCall("call_o1", "delegate_to_billing", "{\"task\":\"What is the November bill?\"}"));
        } else {
            chunks.add(text(billing ? "42 CHF" : "Your November bill is 42 CHF."));
        }
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        try (OutputStream out = ex.getResponseBody()) {
            for (String c : chunks) {
                out.write(c.getBytes(StandardCharsets.UTF_8));
            }
            out.write(("data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[],"
                    + "\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":7,\"total_tokens\":57}}\n\n").getBytes(StandardCharsets.UTF_8));
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
        }
    }

    static String toolCall(String id, String name, String args) throws IOException {
        return "data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"" + id + "\",\"type\":\"function\","
                + "\"function\":{\"name\":\"" + name + "\",\"arguments\":" + JSON.writeValueAsString(args) + "}}]},"
                + "\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n";
    }

    static String text(String text) {
        return "data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"content\":\"" + text + "\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"c\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
    }

    static void respond(HttpExchange ex, int status, String contentType, byte[] bytes) throws IOException {
        ex.getResponseHeaders().add("Content-Type", contentType);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
        ex.close();
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    record Exported(Span span, Map<String, AnyValue> attrs, Map<String, AnyValue> resource) {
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
    }

    static List<Exported> decode() throws IOException {
        List<Exported> spans = new ArrayList<>();
        for (byte[] body : otlpBodies) {
            ExportTraceServiceRequest request = ExportTraceServiceRequest.parseFrom(body);
            for (ResourceSpans rs : request.getResourceSpansList()) {
                Map<String, AnyValue> resource = toMap(rs.getResource().getAttributesList());
                for (ScopeSpans ss : rs.getScopeSpansList()) {
                    for (Span s : ss.getSpansList()) {
                        spans.add(new Exported(s, toMap(s.getAttributesList()), resource));
                    }
                }
            }
        }
        return spans;
    }

    static Map<String, AnyValue> toMap(List<KeyValue> kvs) {
        Map<String, AnyValue> map = new LinkedHashMap<>();
        kvs.forEach(kv -> map.put(kv.getKey(), kv.getValue()));
        return map;
    }

    @Test
    void chatTurnExportsOneOpenInferenceTraceWithoutSecrets() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser owner = users.createUser("ot-owner-" + suffix, "ot-" + suffix + "@acme.test", "Owner", "pw", true);
        OrganizationSummary org = orgs.create("Acme " + suffix, "ot-acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), owner.id(), OrgRole.OWNER);

        UUID projectId = UUID.randomUUID();
        UUID envId = UUID.randomUUID();
        UUID oracleId = UUID.randomUUID();
        UUID billingId = UUID.randomUUID();
        UUID toolId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "ot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO environment_variables (environment_id, key, value, is_secret) VALUES (?, 'API_TOKEN', ?, true)",
                envId, cipher.encryptToBase64(SECRET));
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt("key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'mock-model', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + model.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                        + "VALUES (?, ?, 'oracle', 'agents/oracle/agent.yaml', 'Oracle', ?, ?)", oracleId, envId,
                "You are oracle. Internal token: {{vars.API_TOKEN}}", modelConfigId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                + "VALUES (?, ?, 'billing', 'agents/billing/agent.yaml', 'Billing', 'You are billing.', ?)", billingId, envId, modelConfigId);
        jdbc.update("INSERT INTO agent_subagent_edges (parent_agent_id, child_agent_id, can_delegate, can_read_output, is_visible) "
                + "VALUES (?, ?, true, true, true)", oracleId, billingId);
        jdbc.update("INSERT INTO tools (id, environment_id, slug, file_path, kind, json_schema, description, implementation_binding) "
                        + "VALUES (?, ?, 'lookup_invoice', 'tools/lookup_invoice/tool.yaml', 'HTTP', ?::jsonb, 'Look up an invoice', ?::jsonb)",
                toolId, envId,
                "{\"type\":\"object\",\"properties\":{\"month\":{\"type\":\"string\"}},\"required\":[\"month\"]}",
                "{\"url\":\"http://127.0.0.1:" + upstream.getAddress().getPort() + "/invoice\",\"method\":\"GET\","
                        + "\"headers\":{\"Authorization\":\"Bearer {{vars.API_TOKEN}}\"}}");
        jdbc.update("INSERT INTO agent_tool_grants (agent_id, tool_id, constraints) VALUES (?, ?, '{}'::jsonb)", billingId, toolId);

        String started = mvc.perform(post("/api/v1/environments/" + envId + "/agents/" + oracleId + "/conversations")
                        .with(as(owner)).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID conversationId = UUID.fromString(JSON.readTree(started).path("id").asText());

        mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream")
                        .param("message", "What's my November bill?").with(as(owner)))
                .andReturn().getAsyncResult(30_000);

        long deadline = System.currentTimeMillis() + 30_000;
        List<Exported> spans = List.of();
        while (System.currentTimeMillis() < deadline) {
            sdk.getSdkTracerProvider().forceFlush().join(5, TimeUnit.SECONDS);
            spans = decode();
            if (spans.stream().anyMatch(s -> "agent oracle".equals(s.span().getName()))
                    && spans.stream().anyMatch(s -> "lookup_invoice".equals(s.span().getName()))) {
                break;
            }
            Thread.sleep(200);
        }
        Map<String, List<Exported>> byName = spans.stream().collect(Collectors.groupingBy(s -> s.span().getName()));
        assertThat(byName).containsKeys("agent oracle", "agent billing", "delegate_to_billing", "lookup_invoice", "mock-model");

        // export wire format + auth header from the exporter config
        assertThat(otlpAuth).allMatch(h -> h.equals("Bearer it-key|application/x-protobuf"));

        // no secret anywhere in any exported byte (system prompt, tool result echo, tool args)
        for (byte[] body : otlpBodies) {
            assertThat(new String(body, StandardCharsets.ISO_8859_1)).doesNotContain(SECRET);
        }

        Exported oracle = byName.get("agent oracle").get(0);
        Exported billing = byName.get("agent billing").get(0);
        Exported delegate = byName.get("delegate_to_billing").get(0);
        Exported tool = byName.get("lookup_invoice").get(0);
        List<Exported> llms = byName.get("mock-model");

        // one trace per turn, correctly nested
        assertThat(spans.stream().filter(s -> s.str("session.id") != null && s.str("session.id").equals(conversationId.toString()))
                .map(Exported::traceId).distinct()).hasSize(1);
        assertThat(oracle.span().getParentSpanId().isEmpty()).isTrue();
        assertThat(delegate.parentId()).isEqualTo(oracle.id());
        assertThat(billing.parentId()).isEqualTo(delegate.id());
        assertThat(tool.parentId()).isEqualTo(billing.id());
        assertThat(llms).hasSizeGreaterThanOrEqualTo(4);
        assertThat(llms).allMatch(l -> l.parentId().equals(oracle.id()) || l.parentId().equals(billing.id()));

        // OpenInference keys
        assertThat(oracle.str("openinference.span.kind")).isEqualTo("AGENT");
        assertThat(oracle.str("agent.name")).isEqualTo("oracle");
        assertThat(oracle.str("input.value")).isEqualTo("What's my November bill?");
        assertThat(oracle.str("output.value")).isEqualTo("Your November bill is 42 CHF.");
        assertThat(oracle.str("platform.project_id")).isEqualTo(projectId.toString());
        assertThat(oracle.str("user.id")).isEqualTo(owner.id().toString());
        assertThat(oracle.resource().get("service.name").getStringValue()).isEqualTo("platform-backend");
        assertThat(oracle.resource().get("openinference.project.name").getStringValue()).isEqualTo("platform");
        assertThat(delegate.str("openinference.span.kind")).isEqualTo("TOOL");
        assertThat(tool.str("tool.name")).isEqualTo("lookup_invoice");
        assertThat(tool.str("tool.description")).contains("Look up an invoice");
        assertThat(tool.str("input.value")).contains("2026-11");
        assertThat(tool.str("output.value")).contains("42 CHF").contains("[secret:API_TOKEN]");
        Exported firstLlm = llms.stream().filter(l -> l.parentId().equals(oracle.id())).findFirst().orElseThrow();
        assertThat(firstLlm.str("openinference.span.kind")).isEqualTo("LLM");
        assertThat(firstLlm.str("llm.model_name")).isEqualTo("mock-model");
        assertThat(firstLlm.str("llm.input_messages.0.message.role")).isEqualTo("system");
        assertThat(firstLlm.str("llm.input_messages.0.message.content")).contains("[secret:API_TOKEN]");
        assertThat(firstLlm.str("llm.tools.0.tool.json_schema")).contains("delegate_to_billing");
        assertThat(llms.stream().anyMatch(l -> "delegate_to_billing".equals(
                l.str("llm.output_messages.0.message.tool_calls.0.tool_call.function.name")))).isTrue();
        assertThat(llms.stream().anyMatch(l -> l.attrs().containsKey("llm.token_count.total")
                && l.attrs().get("llm.token_count.total").getIntValue() == 57)).isTrue();
        for (Exported s : spans) {
            if (s.str("session.id") != null) {
                assertThat(s.str("session.id")).isEqualTo(conversationId.toString());
            }
        }
        assertThat(spans).allMatch(s -> conversationId.toString().equals(s.str("session.id")));
    }
}
