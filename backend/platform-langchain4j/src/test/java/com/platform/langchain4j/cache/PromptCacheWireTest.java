package com.platform.langchain4j.cache;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.langchain4j.assembly.ChatModelFactoryImpl;
import com.platform.langchain4j.memory.SystemFirstChatMemory;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What actually goes over the wire, through the real {@link ChatModelFactoryImpl} and LangChain4j's
 * own HTTP client, against a loopback OpenAI-compatible endpoint.
 */
class PromptCacheWireTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String COMPLETION = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m",
             "choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1200,"completion_tokens":2,"total_tokens":1202,
                      "prompt_tokens_details":{"cached_tokens":1024}}}""";

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final ChatModelFactoryImpl factory = new ChatModelFactoryImpl(null);

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = COMPLETION.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ModelConfig config(String promptCacheJson) throws Exception {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        params.put("maxTokens", 256);
        if (promptCacheJson != null) {
            params.set("promptCache", MAPPER.readTree(promptCacheJson));
        }
        return new ModelConfig(UUID.randomUUID(), null, Provider.OPENAI_COMPATIBLE, "gateway-model", params, null, null,
                1, 10, 2.0);
    }

    private String send(ModelConfig config, ChatMemory memory) {
        ChatModel model = factory.createChatModel(config, "test-key");
        bodies.clear();
        model.chat(memory.messages());
        assertThat(bodies).hasSize(1);
        return bodies.get(0);
    }

    private static ChatMemory secondTurn(boolean systemFirst) {
        ChatMemory memory = MessageWindowChatMemory.withMaxMessages(20);
        memory.add(UserMessage.from("hi"));
        memory.add(AiMessage.from("hello"));
        ChatMemory used = systemFirst ? SystemFirstChatMemory.wrap(memory) : memory;
        used.add(SystemMessage.from("You are a helpful agent."));
        used.add(UserMessage.from("what now?"));
        return used;
    }

    @Test
    void cachingOffSendsTheSameBytesAsAModelWithoutTheSetting() throws Exception {
        String without = send(config(null), secondTurn(false));
        String disabled = send(config("{\"enabled\":false,\"ttl\":\"1h\"}"), secondTurn(false));
        assertThat(disabled).isEqualTo(without);
        assertThat(without).doesNotContain("cache_control");
    }

    @Test
    void cachingOnAddsBreakpointsToAnOtherwiseIdenticalRequest() throws Exception {
        String off = send(config(null), secondTurn(false));
        String on = send(config("{\"enabled\":true,\"ttl\":\"5m\"}"), secondTurn(false));
        assertThat(on).contains("\"cache_control\":{\"type\":\"ephemeral\"}");

        // Stripping the breakpoints (and the block wrapping) gives back the original request.
        JsonNode stripped = MAPPER.readTree(on);
        for (JsonNode message : stripped.get("messages")) {
            JsonNode content = message.get("content");
            if (content != null && content.isArray()) {
                ((ObjectNode) message).put("content", content.get(0).get("text").asText());
            }
        }
        assertThat(stripped).isEqualTo(MAPPER.readTree(off));
    }

    @Test
    void systemMessageIsFirstOnTheWireFromTurnTwo() throws Exception {
        JsonNode drifted = MAPPER.readTree(send(config(null), secondTurn(false))).get("messages");
        assertThat(roles(drifted)).containsExactly("user", "assistant", "system", "user");

        JsonNode ordered = MAPPER.readTree(send(config("{\"enabled\":true}"), secondTurn(true))).get("messages");
        assertThat(roles(ordered)).containsExactly("system", "user", "assistant", "user");
        assertThat(ordered.get(0).get("content").get(0).has("cache_control")).isTrue();
    }

    @Test
    void cachedTokensAreReadFromTheResponse() throws Exception {
        ChatModel model = factory.createChatModel(config("{\"enabled\":true}"), "test-key");
        ChatResponse response = model.chat(dev.langchain4j.model.chat.request.ChatRequest.builder()
                .messages(UserMessage.from("hi")).build());
        PromptCacheUsage cache = PromptCacheUsage.from(response.tokenUsage());
        assertThat(cache.cacheRead()).isEqualTo(1024);
        assertThat(cache.promptTotal()).isEqualTo(1200);
    }

    private static List<String> roles(JsonNode messages) {
        return java.util.stream.StreamSupport.stream(messages.spliterator(), false)
                .map(m -> m.get("role").asText()).toList();
    }
}
