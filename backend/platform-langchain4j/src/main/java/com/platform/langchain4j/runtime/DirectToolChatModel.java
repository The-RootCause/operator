package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * A scripted {@link StreamingChatModel} for {@code runtime.directTool} agents: zero LLM tokens and no
 * model config. Driven by AiServices exactly like a real provider:
 * <ol>
 *   <li><b>First call</b> (no result for the tool after the last user message): streams exactly one tool
 *       call — {@code onPartialToolCall} with the full arguments, then {@code onCompleteToolCall}, then
 *       {@code onCompleteResponse} with an {@link AiMessage} carrying the request and
 *       {@link FinishReason#TOOL_EXECUTION}. {@code onCompleteToolCall} is what makes LangChain4j start the
 *       tool when tools run concurrently ({@code executeToolsConcurrently}); without it the tool future is
 *       never created and a tool-only turn fails.</li>
 *   <li><b>Second call</b> (the tool result is in the request): streams the rendered message as one
 *       partial response and completes with {@link FinishReason#STOP}.</li>
 * </ol>
 * Templates are rendered by the caller-supplied {@code render(template, input)} function, which resolves
 * {@code state}/{@code vars} live (so a tool that wrote state is visible to the message). {@code input}
 * is {@code baseInput} (e.g. {@code message}, {@code reason}) plus, for the message,
 * {@code toolResult} (the tool's output, parsed as JSON when it is JSON).
 */
public class DirectToolChatModel implements StreamingChatModel {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final DirectToolOptions options;
    private final JsonNode baseInput;
    private final BiFunction<String, JsonNode, String> render;

    public DirectToolChatModel(DirectToolOptions options, JsonNode baseInput, BiFunction<String, JsonNode, String> render) {
        this.options = options;
        this.baseInput = baseInput == null || !baseInput.isObject() ? JSON.createObjectNode() : baseInput;
        this.render = render;
    }

    @Override
    public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
        try {
            ToolExecutionResultMessage result = toolResultSinceLastUserMessage(request.messages());
            if (result == null) {
                emitToolCall(handler);
            } else {
                emitMessage(handler, result);
            }
        } catch (RuntimeException e) {
            handler.onError(e);
        }
    }

    private void emitToolCall(StreamingChatResponseHandler handler) {
        String arguments = renderArguments().toString();
        ToolExecutionRequest toolRequest = ToolExecutionRequest.builder()
                .id("direct_" + UUID.randomUUID().toString().replace("-", ""))
                .name(options.tool())
                .arguments(arguments)
                .build();
        handler.onPartialToolCall(PartialToolCall.builder()
                .index(0)
                .id(toolRequest.id())
                .name(toolRequest.name())
                .partialArguments(arguments)
                .build());
        handler.onCompleteToolCall(new CompleteToolCall(0, toolRequest));
        handler.onCompleteResponse(ChatResponse.builder()
                .aiMessage(AiMessage.from(List.of(toolRequest)))
                .finishReason(FinishReason.TOOL_EXECUTION)
                .tokenUsage(new TokenUsage(0, 0))
                .build());
    }

    private void emitMessage(StreamingChatResponseHandler handler, ToolExecutionResultMessage result) {
        ObjectNode input = baseInput.deepCopy();
        input.set("toolResult", parseOrText(result.text()));
        DirectToolOptions.MessageTemplate message = options.message();
        String selected = message.isSwitch() ? render.apply(message.select(), input) : null;
        String text = render.apply(message.pick(selected), input);
        if (text == null) {
            text = "";
        }
        if (!text.isEmpty()) {
            handler.onPartialResponse(text);
        }
        handler.onCompleteResponse(ChatResponse.builder()
                .aiMessage(AiMessage.from(text))
                .finishReason(FinishReason.STOP)
                .tokenUsage(new TokenUsage(0, 0))
                .build());
    }

    /** Every string leaf of {@code arguments} rendered as a template; other values pass through. */
    JsonNode renderArguments() {
        return renderLeaves(options.arguments() == null ? JSON.createObjectNode() : options.arguments());
    }

    private JsonNode renderLeaves(JsonNode node) {
        if (node.isTextual()) {
            return JSON.getNodeFactory().textNode(render.apply(node.asText(), baseInput));
        }
        if (node.isObject()) {
            ObjectNode out = JSON.createObjectNode();
            node.fields().forEachRemaining(e -> out.set(e.getKey(), renderLeaves(e.getValue())));
            return out;
        }
        if (node.isArray()) {
            var out = JSON.createArrayNode();
            node.forEach(child -> out.add(renderLeaves(child)));
            return out;
        }
        return node;
    }

    private ToolExecutionResultMessage toolResultSinceLastUserMessage(List<ChatMessage> messages) {
        ToolExecutionResultMessage found = null;
        for (ChatMessage message : messages) {
            if (message instanceof UserMessage) {
                found = null;
            } else if (message instanceof ToolExecutionResultMessage toolResult && options.tool().equals(toolResult.toolName())) {
                found = toolResult;
            }
        }
        return found;
    }

    private static JsonNode parseOrText(String text) {
        if (text == null) {
            return JSON.nullNode();
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                return JSON.readTree(trimmed);
            } catch (Exception ignored) {
                // not JSON after all
            }
        }
        return JSON.getNodeFactory().textNode(text);
    }
}
