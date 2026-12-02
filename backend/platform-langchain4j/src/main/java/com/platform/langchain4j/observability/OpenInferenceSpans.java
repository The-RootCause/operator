package com.platform.langchain4j.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.internal.JsonSchemaElementJsonUtils;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.platform.langchain4j.observability.OpenInferenceAttributes.*;

/**
 * Writes OpenInference attributes onto spans, honouring the global content-capture switch
 * ({@code OBSERVABILITY_CAPTURE_CONTENT}): with capture off, no message bodies, input/output values,
 * tool arguments/results or document text are ever set — only kinds, names, model/provider,
 * invocation parameters, tool schemas, scores/ids and token counts. Every setter is a no-op on a
 * non-recording span (nothing configured → nothing computed).
 */
public final class OpenInferenceSpans {

    private static final Logger log = LoggerFactory.getLogger(OpenInferenceSpans.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final boolean captureContent;

    public OpenInferenceSpans(boolean captureContent) {
        this.captureContent = captureContent;
    }

    public boolean captureContent() {
        return captureContent;
    }

    public void kind(Span span, String kind) {
        span.setAttribute(SPAN_KIND, kind);
    }

    public void input(Span span, String value, String mimeType) {
        if (captureContent && value != null && span.isRecording()) {
            span.setAttribute(INPUT_VALUE, value);
            span.setAttribute(INPUT_MIME_TYPE, mimeType);
        }
    }

    public void output(Span span, String value, String mimeType) {
        if (captureContent && value != null && span.isRecording()) {
            span.setAttribute(OUTPUT_VALUE, value);
            span.setAttribute(OUTPUT_MIME_TYPE, mimeType);
        }
    }

    /** JSON-or-text: a value that parses as a JSON object/array is labelled application/json. */
    public static String mimeOf(String value) {
        if (value == null) {
            return MIME_TEXT;
        }
        String t = value.trim();
        if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
            try {
                JSON.readTree(t);
                return MIME_JSON;
            } catch (JsonProcessingException e) {
                return MIME_TEXT;
            }
        }
        return MIME_TEXT;
    }

    public void metadata(Span span, Map<String, ?> metadata) {
        if (metadata != null && !metadata.isEmpty() && span.isRecording()) {
            span.setAttribute(METADATA, json(metadata));
        }
    }

    /** {@code llm.input_messages} / {@code llm.output_messages} flattened per the spec. */
    public void messages(Span span, String prefix, List<? extends ChatMessage> messages) {
        if (!captureContent || messages == null || !span.isRecording()) {
            return;
        }
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage message = messages.get(i);
            String base = prefix + "." + i + ".";
            span.setAttribute(base + MESSAGE_ROLE, role(message.type()));
            String content = contentOf(message);
            if (content != null) {
                span.setAttribute(base + MESSAGE_CONTENT, content);
            }
            if (message instanceof ToolExecutionResultMessage result) {
                if (result.id() != null) {
                    span.setAttribute(base + MESSAGE_TOOL_CALL_ID, result.id());
                }
                if (result.toolName() != null) {
                    span.setAttribute(base + MESSAGE_NAME, result.toolName());
                }
            }
            if (message instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                List<ToolExecutionRequest> calls = ai.toolExecutionRequests();
                for (int j = 0; j < calls.size(); j++) {
                    ToolExecutionRequest call = calls.get(j);
                    String callBase = base + MESSAGE_TOOL_CALLS + "." + j + ".";
                    if (call.id() != null) {
                        span.setAttribute(callBase + TOOL_CALL_ID, call.id());
                    }
                    if (call.name() != null) {
                        span.setAttribute(callBase + TOOL_CALL_FUNCTION_NAME, call.name());
                    }
                    if (call.arguments() != null) {
                        span.setAttribute(callBase + TOOL_CALL_FUNCTION_ARGUMENTS, call.arguments());
                    }
                }
            }
        }
    }

    /** {@code llm.tools.N.tool.json_schema} (schemas are metadata, kept with capture off). */
    public void tools(Span span, List<ToolSpecification> tools) {
        if (tools == null || !span.isRecording()) {
            return;
        }
        for (int i = 0; i < tools.size(); i++) {
            span.setAttribute(indexed(LLM_TOOLS, i, TOOL_JSON_SCHEMA), json(toolSchema(tools.get(i))));
        }
    }

    public static Map<String, Object> toolSchema(ToolSpecification spec) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", spec.name());
        if (spec.description() != null) {
            function.put("description", spec.description());
        }
        if (spec.parameters() != null) {
            // JsonObjectSchema isn't Jackson-serializable; LangChain4j's own helper converts it.
            function.put("parameters", JsonSchemaElementJsonUtils.toMap(spec.parameters()));
        }
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("type", "function");
        tool.put("function", function);
        return tool;
    }

    /** {@code <prefix>.N.document.{id,score,content,metadata}} for RAG contents. */
    public void documents(Span span, String prefix, List<Content> contents) {
        if (contents == null || !span.isRecording()) {
            return;
        }
        for (int i = 0; i < contents.size(); i++) {
            Content c = contents.get(i);
            String base = prefix + "." + i + ".";
            Object id = c.metadata() == null ? null : c.metadata().get(ContentMetadata.EMBEDDING_ID);
            if (id != null) {
                span.setAttribute(base + DOCUMENT_ID, String.valueOf(id));
            }
            Object score = c.metadata() == null ? null : c.metadata().get(ContentMetadata.SCORE);
            if (score instanceof Number n) {
                span.setAttribute(base + DOCUMENT_SCORE, n.doubleValue());
            } else if (score != null) {
                try {
                    span.setAttribute(base + DOCUMENT_SCORE, Double.parseDouble(score.toString()));
                } catch (NumberFormatException ignored) {
                    // not numeric; skip
                }
            }
            if (captureContent && c.textSegment() != null) {
                span.setAttribute(base + DOCUMENT_CONTENT, c.textSegment().text());
                Map<String, Object> md = c.textSegment().metadata() == null ? Map.of() : c.textSegment().metadata().toMap();
                if (!md.isEmpty()) {
                    span.setAttribute(base + DOCUMENT_METADATA, json(md));
                }
            }
        }
    }

    public static String role(ChatMessageType type) {
        return switch (type) {
            case SYSTEM -> "system";
            case USER -> "user";
            case AI -> "assistant";
            case TOOL_EXECUTION_RESULT -> "tool";
            default -> type.toString().toLowerCase();
        };
    }

    public static String contentOf(ChatMessage message) {
        if (message instanceof SystemMessage systemMessage) {
            return systemMessage.text();
        }
        if (message instanceof UserMessage userMessage) {
            if (userMessage.hasSingleText()) {
                return userMessage.singleText();
            }
            StringBuilder text = new StringBuilder();
            userMessage.contents().forEach(c -> {
                if (c instanceof TextContent t) {
                    text.append(text.isEmpty() ? "" : "\n").append(t.text());
                }
            });
            return text.isEmpty() ? null : text.toString();
        }
        if (message instanceof AiMessage aiMessage) {
            return aiMessage.text();
        }
        if (message instanceof ToolExecutionResultMessage toolResult) {
            return toolResult.text();
        }
        return null;
    }

    /**
     * {@code llm.provider} (hosting provider) per the OpenInference well-known values; falls back to
     * the lower-cased enum name.
     */
    public static String provider(ModelProvider modelProvider) {
        if (modelProvider == null) {
            return null;
        }
        return switch (modelProvider) {
            case OPEN_AI -> "openai";
            case ANTHROPIC -> "anthropic";
            case OLLAMA -> "ollama";
            case AZURE_OPEN_AI -> "azure";
            case AMAZON_BEDROCK -> "aws";
            case GOOGLE_AI_GEMINI, GOOGLE_GENAI, GOOGLE_VERTEX_AI_GEMINI, GOOGLE_VERTEX_AI_ANTHROPIC -> "google";
            case MISTRAL_AI -> "mistralai";
            default -> modelProvider.name().toLowerCase();
        };
    }

    /**
     * {@code llm.system} (model family / API shape) — only set when it is one of the spec's
     * well-known values; Ollama and other OpenAI-compatible hosts have no defined system.
     */
    public static String system(ModelProvider modelProvider) {
        if (modelProvider == null) {
            return null;
        }
        return switch (modelProvider) {
            case OPEN_AI, AZURE_OPEN_AI -> "openai";
            case ANTHROPIC, GOOGLE_VERTEX_AI_ANTHROPIC -> "anthropic";
            case MISTRAL_AI -> "mistralai";
            case GOOGLE_AI_GEMINI, GOOGLE_GENAI -> "google";
            case GOOGLE_VERTEX_AI_GEMINI -> "vertexai";
            case AMAZON_BEDROCK -> "amazon";
            default -> null;
        };
    }

    /** Platform providers we can label precisely ({@code OPENAI_COMPATIBLE} is unknown by design). */
    public static boolean isKnownPlatformProvider(String platformProvider) {
        return platformProvider != null && !platformProvider.equals("OPENAI_COMPATIBLE");
    }

    /** {@code llm.provider} for a {@code com.platform.domain.Provider} name. */
    public static String providerOfPlatform(String platformProvider) {
        return switch (platformProvider) {
            case "OPENAI" -> "openai";
            case "ANTHROPIC" -> "anthropic";
            case "AZURE_OPENAI" -> "azure";
            case "BEDROCK" -> "aws";
            case "OLLAMA" -> "ollama";
            case "VERTEX_AI", "GOOGLE_AI_GEMINI" -> "google";
            case "MISTRAL_AI" -> "mistralai";
            case "WATSONX" -> "ibm";
            default -> platformProvider.toLowerCase();
        };
    }

    /** {@code llm.system} for a platform provider; {@code null} when the model family is unknown (Ollama, HF...). */
    public static String systemOfPlatform(String platformProvider) {
        return switch (platformProvider) {
            case "OPENAI", "AZURE_OPENAI" -> "openai";
            case "ANTHROPIC" -> "anthropic";
            case "VERTEX_AI" -> "vertexai";
            case "GOOGLE_AI_GEMINI" -> "google";
            case "MISTRAL_AI" -> "mistralai";
            case "BEDROCK" -> "amazon";
            default -> null;
        };
    }

    public static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            log.debug("Failed to serialize tracing attribute value", e);
            return String.valueOf(value);
        }
    }
}
