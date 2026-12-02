package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.domain.Agent;
import com.platform.domain.KnowledgeBase;
import com.platform.domain.ModelConfig;
import com.platform.domain.Tool;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.transformer.QueryTransformer;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Everything {@link AgentAssembler} needs to build one agent's {@link Assistant} for one chat
 * turn — all of it already resolved by the caller (this module never touches Postgres or git).
 *
 * <p>Deviations from the original spec's literal record:
 * <ul>
 *   <li>{@code embeddingModelsByKnowledgeBaseId} was added — building a {@code ContentRetriever}
 *       needs a live {@code EmbeddingModel} per KB to embed the query text, which (like the chat
 *       model) requires provider/credential resolution this module doesn't do itself.
 *   <li>{@code delegatableChildren} was added — see {@link DelegatableChild}'s javadoc.
 *   <li>{@code subagentDelegate} is typed {@code Function<SubagentDelegationRequest, Assistant>}
 *       rather than {@code Function<UUID, Object>} — see {@link SubagentDelegationRequest}'s javadoc
 *       for why the depth/cycle-checked {@code ExecutionContext} needs to travel with the child id.
 *   <li>{@code conversationId} was added — {@code HttpToolExecutor}/{@code JsSandboxToolExecutor}
 *       need it (via {@code ToolAccessContext}, built from this field in
 *       {@code AgentAssemblerImpl.addGrantedTools}) to resolve/persist the {@code state} variable
 *       namespace against the right {@code conversation_state} rows. {@code null} for a delegated
 *       subagent turn that has no conversation row of its own (see
 *       {@code TurnContextAssembler}'s class javadoc) or a standalone test-run assembly.
 *   <li>{@code grantConstraintsByToolId} was added — per-grant {@code agent_tool_grants.constraints}
 *       (a {@link GrantConstraints} per granted tool id, keyed the same as
 *       {@code grantedTools}' own ids), threaded through so {@code AgentAssemblerImpl} can apply a
 *       grant's {@code descriptionOverride} to the tool's exposed {@link
 *       dev.langchain4j.agent.tool.ToolSpecification} and {@code ToolSpecFactoryImpl} can wrap the
 *       executor with a {@code ParamBindingToolExecutor} when the grant carries
 *       {@code paramBindings}. Never {@code null}; absent from the map (not an empty
 *       {@code GrantConstraints}) for a tool with a plain, override-free grant.
 * </ul>
 */
public record AssemblyRequest(
        Agent agent,
        ModelConfig modelConfig,
        String decryptedApiKey,
        List<Tool> grantedTools,
        List<KnowledgeBase> linkedKnowledgeBases,
        Map<UUID, EmbeddingModel> embeddingModelsByKnowledgeBaseId,
        DataSource dataSource,
        ChatMemory chatMemory,
        List<DelegatableChild> delegatableChildren,
        Function<SubagentDelegationRequest, Assistant> subagentDelegate,
        ExecutionContext executionContext,
        UUID conversationId,
        Map<UUID, GrantConstraints> grantConstraintsByToolId,
        /*
         * Fully-built per-KB retrievers (vector store connection + effective retrieval settings +
         * optional re-ranker, all resolved by platform-application). A KB id present here wins
         * over the legacy built-in-pgvector path (embeddingModelsByKnowledgeBaseId + dataSource).
         */
        Map<UUID, ContentRetriever> knowledgeRetrieversByKnowledgeBaseId,
        /*
         * Top-level hop routing (transfer/return tools, prompt input, conversation prompt sections);
         * null for delegated children, draft tests and every pre-routing caller. See docs/agent-routing.md.
         */
        TurnRouting routing,
        /*
         * Agent-level query rewrite (runtime.retrieval.queryTransform, docs/retrieval.md): replaces the
         * default CompressingQueryTransformer in the retrieval augmentor; null = the default.
         */
        QueryTransformer queryTransformer
) {

    /** A copy with the agent-level query transformer set. */
    public AssemblyRequest withQueryTransformer(QueryTransformer transformer) {
        return new AssemblyRequest(
                agent, modelConfig, decryptedApiKey, grantedTools, linkedKnowledgeBases,
                embeddingModelsByKnowledgeBaseId, dataSource, chatMemory, delegatableChildren,
                subagentDelegate, executionContext, conversationId, grantConstraintsByToolId,
                knowledgeRetrieversByKnowledgeBaseId, routing, transformer);
    }

    /** True when the agent runs {@code runtime.directTool} (scripted, no model config needed). */
    public boolean isDirectTool() {
        return agent != null && AgentRuntimeOptions.lenient(agent.runtime()).isDirectTool();
    }

    /**
     * Returns a copy of this request with only {@code modelConfig}/{@code decryptedApiKey} swapped
     * — everything else (agent, tools, memory, execution context, ...) stays identical. Used by
     * {@code platform-application}'s {@code ModelFallbackRetryExecutor} to rebuild an
     * {@link AssemblyRequest} for each model in a fallback chain without duplicating the rest of
     * this turn's assembly context.
     */
    public AssemblyRequest withModel(ModelConfig modelConfig, String decryptedApiKey) {
        return new AssemblyRequest(
                agent, modelConfig, decryptedApiKey, grantedTools, linkedKnowledgeBases,
                embeddingModelsByKnowledgeBaseId, dataSource, chatMemory, delegatableChildren,
                subagentDelegate, executionContext, conversationId, grantConstraintsByToolId,
                knowledgeRetrieversByKnowledgeBaseId, routing, queryTransformer);
    }

    /**
     * One granted tool's own {@code agent_tool_grants.constraints}, unpacked — mirrors the shape
     * {@code AgentToolGrantService.ToolSummary} already exposes over the REST API:
     * {@code descriptionOverride} ({@code null} when the grant uses the tool's own {@code
     * description} as-is) and {@code paramBindings} (an object keyed by parameter name, each value
     * shaped {@code {"source": "state"|"global"|"agent"|"caller", "key": "..."}}; never {@code
     * null}, an empty object when unset).
     */
    public record GrantConstraints(String descriptionOverride, JsonNode paramBindings) {
    }
}
