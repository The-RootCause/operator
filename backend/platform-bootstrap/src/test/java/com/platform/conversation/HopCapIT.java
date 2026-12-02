package com.platform.conversation;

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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The agent-routing hop cap end to end (docs/agent-routing.md): real Postgres, the real
 * {@code GET /api/v1/conversations/{id}/messages/stream} SSE endpoint, and a scripted streaming
 * OpenAI-compatible model that always calls a routing tool ({@code transfer_to_<slug>} when it is
 * offered, else {@code return_to_caller}), so two agents with TRANSFER edges to each other loop
 * until {@code platform.chat.max-agent-hops} (3 here) stops them. The user then gets the configured
 * fallback (no hop wrote text) or the last hop's text, plus a {@code hop_cap_reached} event.
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.public-base-url=http://app.test",
        "platform.chat.max-agent-hops=3",
        "platform.chat.hop-cap-fallback-message=Sorry, that took too many hand-offs. Please try again.",
        // MockMvc SSE requests can race on inserting the JDBC session row (see HumanHandoffIT).
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.session.SessionAutoConfiguration"})
@AutoConfigureMockMvc
class HopCapIT {

    static final String FALLBACK = "Sorry, that took too many hand-offs. Please try again.";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    static final ObjectMapper JSON = new ObjectMapper();
    static HttpServer model;
    static final List<String> chatBodies = new CopyOnWriteArrayList<>();
    /** When true, every hop streams "<AGENT> hop N." before calling its routing tool. */
    static volatile boolean hopsWriteText;

    @Autowired MockMvc mvc;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.platform.application.crypto.AesGcmCipher cipher;

    PlatformUser member;
    UUID envId;
    UUID frontId;

    @BeforeAll
    static void startModel() throws IOException {
        model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.setExecutor(Executors.newCachedThreadPool());
        model.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            chatBodies.add(body);
            int hop = chatBodies.size();
            String who = body.contains("You are FRONT.") ? "FRONT" : "BILLING";
            String tool = body.contains("transfer_to_billing") ? "transfer_to_billing"
                    : body.contains("transfer_to_front") ? "transfer_to_front" : "return_to_caller";
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream out = ex.getResponseBody()) {
                if (hopsWriteText) {
                    chunk(out, "{\"role\":\"assistant\",\"content\":\"" + who + " hop " + hop + ".\"}", null);
                }
                String args = JSON.writeValueAsString("{\"reason\":\"loop\"}");
                chunk(out, "{\"role\":\"assistant\",\"tool_calls\":[{\"index\":0,\"id\":\"call_" + hop + "\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"" + tool + "\",\"arguments\":" + args + "}}]}", null);
                chunk(out, "{}", "\"tool_calls\"");
                out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            }
        });
        model.start();
    }

    static void chunk(OutputStream out, String delta, String finishReason) throws IOException {
        out.write(("data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
                + "\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + finishReason + "}]}\n\n")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @AfterAll
    static void stopModel() {
        model.stop(0);
    }

    @BeforeEach
    void setUp() {
        chatBodies.clear();
        hopsWriteText = false;
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        PlatformUser owner = users.createUser("hc-owner-" + suffix, "hc-owner-" + suffix + "@example.test", "Owner", "pw", true);
        member = users.createUser("hc-member-" + suffix, "hc-member-" + suffix + "@example.test", "Member", "pw", true);
        OrganizationSummary org = orgs.create("Org " + suffix, "hc-org-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);

        UUID projectId = UUID.randomUUID();
        envId = UUID.randomUUID();
        frontId = UUID.randomUUID();
        UUID billingId = UUID.randomUUID();
        UUID modelConfigId = UUID.randomUUID();
        UUID apiKeyId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        jdbc.update("INSERT INTO api_keys (id, organization_id, scope, provider, name, encrypted_value, created_by_principal) "
                + "VALUES (?, ?, 'PROVIDER', 'OPENAI_COMPATIBLE', 'k', ?, 'test')", apiKeyId, org.id(), cipher.encrypt("test-key"));
        jdbc.update("INSERT INTO model_configs (id, project_id, provider, model_name, params, api_key_id) VALUES "
                        + "(?, ?, 'OPENAI_COMPATIBLE', 'm', ?::jsonb, ?)", modelConfigId, projectId,
                "{\"baseUrl\":\"http://127.0.0.1:" + model.getAddress().getPort() + "/v1\"}", apiKeyId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                + "VALUES (?, ?, 'front', 'agents/front/agent.yaml', 'Front', 'You are FRONT.', ?)", frontId, envId, modelConfigId);
        jdbc.update("INSERT INTO agents (id, environment_id, slug, file_path, name, instructions_text, model_config_id) "
                + "VALUES (?, ?, 'billing', 'agents/billing/agent.yaml', 'Billing', 'You are BILLING.', ?)", billingId, envId, modelConfigId);
        String edge = "INSERT INTO agent_subagent_edges (parent_agent_id, child_agent_id, can_delegate, can_read_output, is_visible, mode) "
                + "VALUES (?, ?, true, true, true, 'TRANSFER')";
        jdbc.update(edge, frontId, billingId);
        jdbc.update(edge, billingId, frontId);
    }

    RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    record Sse(String event, String data) {
    }

    UUID startConversation() throws Exception {
        String body = mvc.perform(post("/api/v1/environments/" + envId + "/agents/" + frontId + "/conversations")
                        .with(as(member)).with(csrf()).contentType("application/json").content("{}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JSON.readTree(body).path("id").asText());
    }

    /** One turn over the SSE endpoint; returns its frames once {@code message.done} (or {@code error}) arrived. */
    List<Sse> turn(UUID conversationId, String message) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/conversations/" + conversationId + "/messages/stream")
                        .param("message", message).with(as(member)).accept("text/event-stream"))
                .andExpect(request().asyncStarted()).andReturn();
        long deadline = System.currentTimeMillis() + 30_000;
        while (true) {
            String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
            List<Sse> frames = parse(raw);
            if (frames.stream().anyMatch(f -> f.event().equals("message.done") || f.event().equals("error"))) {
                return frames;
            }
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("no message.done within 30s; got: " + raw);
            }
            Thread.sleep(50);
        }
    }

    static List<Sse> parse(String raw) {
        List<Sse> frames = new ArrayList<>();
        for (String block : raw.split("\n\n")) {
            String event = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) {
                    event = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    // SSE: one leading space after the colon is the separator, not data.
                    String value = line.substring("data:".length());
                    data.append(value.startsWith(" ") ? value.substring(1) : value);
                }
            }
            if (event != null) {
                frames.add(new Sse(event, data.toString()));
            }
        }
        return frames;
    }

    static JsonNode only(List<Sse> frames, String event) throws IOException {
        List<Sse> matching = frames.stream().filter(f -> f.event().equals(event)).toList();
        assertThat(matching).as("exactly one '%s' frame in %s", event, frames).hasSize(1);
        return JSON.readTree(matching.get(0).data());
    }

    @Test
    void transferLoopWithoutTextEndsAtTheCapWithTheFallbackReply() throws Exception {
        UUID conversationId = startConversation();

        List<Sse> frames = turn(conversationId, "where is my invoice?");

        assertThat(chatBodies).as("one model call per hop, then the cap").hasSize(3);
        JsonNode capped = only(frames, "hop_cap_reached");
        assertThat(capped.path("maxHops").asInt()).isEqualTo(3);
        assertThat(capped.path("fallback").asBoolean()).isTrue();
        assertThat(frames).noneMatch(f -> f.event().equals("error"));
        List<JsonNode> transfers = new ArrayList<>();
        for (Sse f : frames) {
            if (f.event().equals("agent_transfer")) {
                transfers.add(JSON.readTree(f.data()));
            }
        }
        assertThat(transfers).extracting(t -> t.path("capped").asBoolean())
                .as("two applied transfers, then the one the cap stopped").containsExactly(false, false, true);
        assertThat(frames.stream().filter(f -> f.event().equals("token")).map(Sse::data).reduce("", String::concat))
                .isEqualTo(FALLBACK);
        assertThat(only(frames, "message.done").path("fullResponse").asText()).isEqualTo(FALLBACK);
        assertThat(frames.get(frames.size() - 1).event()).isEqualTo("message.done");

        String stored = jdbc.queryForObject("SELECT content FROM conversation_messages WHERE conversation_id = ? "
                + "AND role = 'assistant' ORDER BY created_at DESC LIMIT 1", String.class, conversationId);
        assertThat(stored).isEqualTo(FALLBACK);
    }

    @Test
    void transferLoopWithTextEndsAtTheCapWithTheLastHopsText() throws Exception {
        hopsWriteText = true;
        UUID conversationId = startConversation();

        List<Sse> frames = turn(conversationId, "where is my invoice?");

        assertThat(chatBodies).hasSize(3);
        JsonNode capped = only(frames, "hop_cap_reached");
        assertThat(capped.path("fallback").asBoolean()).isFalse();
        String reply = only(frames, "message.done").path("fullResponse").asText();
        assertThat(reply).endsWith("FRONT hop 3.").doesNotContain(FALLBACK);
        assertThat(frames.stream().filter(f -> f.event().equals("token")).map(Sse::data).reduce("", String::concat))
                .contains("FRONT hop 3.").doesNotContain(FALLBACK);
    }
}
