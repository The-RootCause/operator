package com.platform.langchain4j.observability;

import io.opentelemetry.api.common.AttributeKey;

import java.util.List;

/**
 * OpenInference semantic-convention attribute names
 * (<a href="https://github.com/Arize-ai/openinference/blob/main/spec/semantic_conventions.md">spec</a>,
 * Python constants in {@code openinference-semantic-conventions}), plus this platform's own
 * {@code platform.*} routing attributes. OpenInference is understood natively by Arize Phoenix / AX
 * and Braintrust, and is plain OTLP for every other backend (Honeycomb, Datadog, a collector, ...).
 *
 * <p>Flattened list attributes use the spec's index form, e.g.
 * {@code llm.input_messages.0.message.role}. JSON-valued attributes ({@code llm.invocation_parameters},
 * {@code metadata}, {@code tool.parameters}, {@code llm.tools.N.tool.json_schema},
 * {@code document.metadata}) are JSON strings.
 */
public final class OpenInferenceAttributes {

    private OpenInferenceAttributes() {
    }

    // --- span kind ----------------------------------------------------------------------------
    public static final String SPAN_KIND = "openinference.span.kind";
    public static final String KIND_LLM = "LLM";
    public static final String KIND_TOOL = "TOOL";
    public static final String KIND_AGENT = "AGENT";
    public static final String KIND_CHAIN = "CHAIN";
    public static final String KIND_RETRIEVER = "RETRIEVER";
    public static final String KIND_RERANKER = "RERANKER";
    public static final String KIND_EMBEDDING = "EMBEDDING";
    public static final String KIND_GUARDRAIL = "GUARDRAIL";

    // --- generic input / output -------------------------------------------------------------
    public static final String INPUT_VALUE = "input.value";
    public static final String INPUT_MIME_TYPE = "input.mime_type";
    public static final String OUTPUT_VALUE = "output.value";
    public static final String OUTPUT_MIME_TYPE = "output.mime_type";
    public static final String MIME_TEXT = "text/plain";
    public static final String MIME_JSON = "application/json";

    // --- context ------------------------------------------------------------------------------
    public static final String SESSION_ID = "session.id";
    public static final String USER_ID = "user.id";
    public static final String METADATA = "metadata";
    public static final String TAG_TAGS = "tag.tags";
    public static final String AGENT_NAME = "agent.name";
    /** Resource attribute Phoenix / Arize use to pick the project. */
    public static final String PROJECT_NAME_RESOURCE = "openinference.project.name";

    // --- LLM ----------------------------------------------------------------------------------
    public static final String LLM_MODEL_NAME = "llm.model_name";
    public static final String LLM_PROVIDER = "llm.provider";
    public static final String LLM_SYSTEM = "llm.system";
    public static final String LLM_INVOCATION_PARAMETERS = "llm.invocation_parameters";
    public static final String LLM_INPUT_MESSAGES = "llm.input_messages";
    public static final String LLM_OUTPUT_MESSAGES = "llm.output_messages";
    public static final String LLM_TOOLS = "llm.tools";
    public static final String LLM_TOKEN_COUNT_PROMPT = "llm.token_count.prompt";
    public static final String LLM_TOKEN_COUNT_COMPLETION = "llm.token_count.completion";
    public static final String LLM_TOKEN_COUNT_TOTAL = "llm.token_count.total";
    /** Prompt tokens served from the provider's prompt cache (a subset of {@link #LLM_TOKEN_COUNT_PROMPT}). */
    public static final String LLM_TOKEN_COUNT_PROMPT_CACHE_READ = "llm.token_count.prompt_details.cache_read";
    /** Prompt tokens written to the provider's prompt cache (a subset of {@link #LLM_TOKEN_COUNT_PROMPT}). */
    public static final String LLM_TOKEN_COUNT_PROMPT_CACHE_WRITE = "llm.token_count.prompt_details.cache_write";

    // message.* (relative to llm.input_messages.N / llm.output_messages.N)
    public static final String MESSAGE_ROLE = "message.role";
    public static final String MESSAGE_CONTENT = "message.content";
    public static final String MESSAGE_NAME = "message.name";
    public static final String MESSAGE_TOOL_CALL_ID = "message.tool_call_id";
    public static final String MESSAGE_TOOL_CALLS = "message.tool_calls";
    // relative to message.tool_calls.N
    public static final String TOOL_CALL_ID = "tool_call.id";
    public static final String TOOL_CALL_FUNCTION_NAME = "tool_call.function.name";
    public static final String TOOL_CALL_FUNCTION_ARGUMENTS = "tool_call.function.arguments";
    // relative to llm.tools.N
    public static final String TOOL_JSON_SCHEMA = "tool.json_schema";

    // --- TOOL spans -----------------------------------------------------------------------------
    public static final String TOOL_NAME = "tool.name";
    public static final String TOOL_DESCRIPTION = "tool.description";
    public static final String TOOL_PARAMETERS = "tool.parameters";

    // --- retrieval / reranker / embedding -----------------------------------------------------
    public static final String RETRIEVAL_DOCUMENTS = "retrieval.documents";
    // relative to *.documents.N
    public static final String DOCUMENT_ID = "document.id";
    public static final String DOCUMENT_CONTENT = "document.content";
    public static final String DOCUMENT_SCORE = "document.score";
    public static final String DOCUMENT_METADATA = "document.metadata";
    public static final String RERANKER_INPUT_DOCUMENTS = "reranker.input_documents";
    public static final String RERANKER_OUTPUT_DOCUMENTS = "reranker.output_documents";
    public static final String RERANKER_QUERY = "reranker.query";
    public static final String RERANKER_MODEL_NAME = "reranker.model_name";
    public static final String RERANKER_TOP_K = "reranker.top_k";
    public static final String EMBEDDING_MODEL_NAME = "embedding.model_name";
    public static final String EMBEDDING_EMBEDDINGS = "embedding.embeddings";
    // relative to embedding.embeddings.N
    public static final String EMBEDDING_TEXT = "embedding.text";

    // --- platform routing (not OpenInference) -------------------------------------------------
    public static final String PLATFORM_PROJECT_ID = "platform.project_id";
    public static final String PLATFORM_ENVIRONMENT_ID = "platform.environment_id";
    public static final AttributeKey<String> PLATFORM_PROJECT_ID_KEY = AttributeKey.stringKey(PLATFORM_PROJECT_ID);
    public static final AttributeKey<String> PLATFORM_ENVIRONMENT_ID_KEY = AttributeKey.stringKey(PLATFORM_ENVIRONMENT_ID);
    public static final AttributeKey<String> SESSION_ID_KEY = AttributeKey.stringKey(SESSION_ID);
    public static final AttributeKey<String> USER_ID_KEY = AttributeKey.stringKey(USER_ID);

    /** Attributes copied from a parent span onto every child at start (routing + grouping). */
    public static final List<AttributeKey<String>> INHERITED_KEYS =
            List.of(PLATFORM_PROJECT_ID_KEY, PLATFORM_ENVIRONMENT_ID_KEY, SESSION_ID_KEY, USER_ID_KEY);

    /** State-change span events ({@code state.update}) carry values too. */
    public static final String STATE_BEFORE = "state.before";
    public static final String STATE_AFTER = "state.after";

    public static String indexed(String prefix, int index, String suffix) {
        return prefix + "." + index + "." + suffix;
    }

    /**
     * Whether {@code key} carries user/model content (message bodies, tool I/O, documents, state
     * values) rather than metadata. With content capture off these are never recorded, and every
     * exporter strips them as a second line of defence. Token counts, model names, roles-free
     * metadata, tool names and tool schemas are kept.
     */
    public static boolean isContentKey(String key) {
        if (key == null) {
            return false;
        }
        if (key.equals(INPUT_VALUE) || key.equals(OUTPUT_VALUE)
                || key.equals(RERANKER_QUERY) || key.equals(STATE_BEFORE) || key.equals(STATE_AFTER)) {
            return true;
        }
        if (key.startsWith(LLM_INPUT_MESSAGES + ".") || key.startsWith(LLM_OUTPUT_MESSAGES + ".")) {
            return true;
        }
        if (key.startsWith(RETRIEVAL_DOCUMENTS + ".") || key.startsWith(RERANKER_INPUT_DOCUMENTS + ".")
                || key.startsWith(RERANKER_OUTPUT_DOCUMENTS + ".")) {
            return key.endsWith("." + DOCUMENT_CONTENT) || key.endsWith("." + DOCUMENT_METADATA);
        }
        return key.startsWith(EMBEDDING_EMBEDDINGS + ".") && key.endsWith("." + EMBEDDING_TEXT);
    }
}
