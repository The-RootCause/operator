package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.agent.AgentRelations;
import com.platform.domain.ToolKind;
import com.platform.sync.ParsedKbSource;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The UI-edit &rarr; definition-file entry point {@code platform-api}'s controllers (and
 * {@code KbSourceService}, {@code FunctionService}, the relation/handoff services, the main-agent
 * call sites) call. A thin facade: every write goes through the shared write path
 * {@link DefinitionWriteService} (where the files live via {@link GitRefs}, the protected-environment
 * gate, compare-and-swap, commit vs pull request, the pending marker, placeholder rollback, audit)
 * from one writer per definition type:
 * <ul>
 *   <li>{@link AgentDefinitionWriter} — agents (agent.yaml);</li>
 *   <li>{@link ToolDefinitionWriter} — tools (tool.yaml);</li>
 *   <li>{@link KnowledgeBaseDefinitionWriter} — knowledge bases (kb.yaml);</li>
 *   <li>{@link FunctionDefinitionWriter} — functions (function.yaml);</li>
 *   <li>{@link AgentRelationsWriter} — an agent's relations (agent.yaml);</li>
 *   <li>{@link KnowledgeBaseSourcesWriter} — a knowledge base's sources (kb.yaml);</li>
 *   <li>{@link MainAgentProvisioner} — the environment's main (Oracle) agent.</li>
 * </ul>
 * Git-backed and gitless projects take the same path: the gitless virtual repository is a
 * {@code GitProviderPort} behind {@code GitWriteService} like every git host (docs/gitless.md).
 * Each write returns a {@link ChangeProposalResult} (direct commit, pull request, stale base) for the
 * controller to map onto HTTP status codes.
 */
@Service
public class GitChangeProposalService {

    private final AgentDefinitionWriter agents;
    private final ToolDefinitionWriter tools;
    private final KnowledgeBaseDefinitionWriter knowledgeBases;
    private final FunctionDefinitionWriter functions;
    private final AgentRelationsWriter agentRelations;
    private final KnowledgeBaseSourcesWriter knowledgeBaseSources;
    private final MainAgentProvisioner mainAgents;

    public GitChangeProposalService(AgentDefinitionWriter agents, ToolDefinitionWriter tools,
                                    KnowledgeBaseDefinitionWriter knowledgeBases, FunctionDefinitionWriter functions,
                                    AgentRelationsWriter agentRelations, KnowledgeBaseSourcesWriter knowledgeBaseSources,
                                    MainAgentProvisioner mainAgents) {
        this.agents = agents;
        this.tools = tools;
        this.knowledgeBases = knowledgeBases;
        this.functions = functions;
        this.agentRelations = agentRelations;
        this.knowledgeBaseSources = knowledgeBaseSources;
        this.mainAgents = mainAgents;
    }

    /**
     * {@code sharedInstructionsText}/{@code guardrailsText}: {@code null} keeps the current value, blank
     * clears it. {@code runtime}: {@code null} (absent) keeps the current runtime options, JSON
     * {@code null} or {@code {}} clears them, anything else is validated ({@code AgentRuntimeOptions}).
     */
    public record AgentChangeInput(
            String name,
            String description,
            String instructionsText,
            String modelConfigRef,
            List<String> toolRefs,
            List<String> knowledgeBaseRefs,
            String sharedInstructionsText,
            String guardrailsText,
            JsonNode runtime) {
    }

    public record ToolChangeInput(
            String description,
            ToolKind kind,
            Map<String, Object> jsonSchema,
            Map<String, Object> implementationBinding,
            Map<String, Object> paramBindings,
            String triggerGuidance) {
    }

    /**
     * {@code embeddingModelConfigRef} is a raw {@code ModelConfig.id} UUID string (same convention
     * as {@code AgentChangeInput.modelConfigRef}); {@code chunkingConfig} is the free-form nested
     * map {@code KnowledgeRetrieverFactoryImpl}/{@code KnowledgeIngestionService} read
     * {@code maxResults}/{@code minScore}/{@code chunkSize} out of, same as a tool's
     * {@code jsonSchema}.
     */
    public record KnowledgeBaseChangeInput(String embeddingModelConfigRef, Map<String, Object> chunkingConfig,
                                           IntegrationChange integrations) {
    }

    /**
     * Vector store / retrieval part of a KB change (docs/integrations-contract.md).
     * {@code setVectorDatabase=false} keeps the current vector database; {@code true} with a null id selects the
     * built-in store. {@code setRetrieval=false} keeps the current settings; {@code true} with null
     * resets to defaults. {@code retrieval} is the raw API object, validated here.
     */
    public record IntegrationChange(boolean setVectorDatabase, UUID vectorDatabaseId, boolean setRetrieval, JsonNode retrieval) {
        public static final IntegrationChange UNCHANGED = new IntegrationChange(false, null, false, null);
    }

    /**
     * Same shape as {@link AgentChangeInput} minus a {@code slug}/id — both are derived here
     * (slug from {@code name}, id via the placeholder row insert) rather than supplied by the caller.
     */
    public record NewAgentInput(
            String name,
            String description,
            String instructionsText,
            String modelConfigRef,
            List<String> toolRefs,
            List<String> knowledgeBaseRefs,
            String sharedInstructionsText,
            String guardrailsText,
            JsonNode runtime) {
    }

    public record NewToolInput(
            String name,
            String description,
            ToolKind kind,
            Map<String, Object> jsonSchema,
            Map<String, Object> implementationBinding,
            Map<String, Object> paramBindings,
            String triggerGuidance) {
    }

    /** Same shape as {@link KnowledgeBaseChangeInput} plus a display {@code name} the slug is derived from (same as {@link NewAgentInput}/{@link NewToolInput}). */
    public record NewKnowledgeBaseInput(String name, String embeddingModelConfigRef, Map<String, Object> chunkingConfig) {
    }

    /** The generated {@code id} alongside the usual write outcome, so a create response can tell the caller what to navigate to. */
    public record NewEntityResult(UUID id, ChangeProposalResult changeResult) {
    }


    // ------------------------------------------------------------------ agents

    /** See {@link AgentDefinitionWriter#proposeNewAgent}. */
    public NewEntityResult proposeNewAgent(UUID environmentId, NewAgentInput input, String actorPrincipalId) {
        return agents.proposeNewAgent(environmentId, input, actorPrincipalId);
    }

    /** See {@link AgentDefinitionWriter#proposeAgentChange}. */
    public ChangeProposalResult proposeAgentChange(
            UUID environmentId, UUID agentId, AgentChangeInput input, String baseBlobSha, String actorPrincipalId) {
        return agents.proposeAgentChange(environmentId, agentId, input, baseBlobSha, actorPrincipalId);
    }

    /** See {@link AgentDefinitionWriter#deleteAgent}. */
    public ChangeProposalResult deleteAgent(UUID environmentId, UUID agentId, String actorPrincipalId) {
        return agents.deleteAgent(environmentId, agentId, actorPrincipalId);
    }

    /** See {@link AgentRelationsWriter#proposeAgentRelationsChange}. */
    public ChangeProposalResult proposeAgentRelationsChange(
            UUID environmentId, UUID agentId, AgentRelations desired, String actorPrincipalId) {
        return agentRelations.proposeAgentRelationsChange(environmentId, agentId, desired, actorPrincipalId);
    }

    /** See {@link AgentRelationsWriter#currentRelations}. */
    public AgentRelations currentRelations(UUID environmentId, UUID agentId) {
        return agentRelations.currentRelations(environmentId, agentId);
    }

    /** See {@link MainAgentProvisioner#getOrCreateMainAgent}. */
    public UUID getOrCreateMainAgent(UUID environmentId, String actorPrincipalId) {
        return mainAgents.getOrCreateMainAgent(environmentId, actorPrincipalId);
    }

    // ------------------------------------------------------------------ tools

    /** See {@link ToolDefinitionWriter#proposeNewTool}. */
    public NewEntityResult proposeNewTool(UUID environmentId, NewToolInput input, String actorPrincipalId) {
        return tools.proposeNewTool(environmentId, input, actorPrincipalId);
    }

    /** See {@link ToolDefinitionWriter#proposeToolChange}. */
    public ChangeProposalResult proposeToolChange(
            UUID environmentId, UUID toolId, ToolChangeInput input, String baseBlobSha, String actorPrincipalId) {
        return tools.proposeToolChange(environmentId, toolId, input, baseBlobSha, actorPrincipalId);
    }

    /** See {@link ToolDefinitionWriter#deleteTool}. */
    public ChangeProposalResult deleteTool(UUID environmentId, UUID toolId, String actorPrincipalId) {
        return tools.deleteTool(environmentId, toolId, actorPrincipalId);
    }

    // ------------------------------------------------------------------ knowledge bases

    /** See {@link KnowledgeBaseDefinitionWriter#proposeNewKnowledgeBase}. */
    public NewEntityResult proposeNewKnowledgeBase(UUID environmentId, NewKnowledgeBaseInput input, String actorPrincipalId) {
        return knowledgeBases.proposeNewKnowledgeBase(environmentId, input, actorPrincipalId);
    }

    /** See {@link KnowledgeBaseDefinitionWriter#proposeKnowledgeBaseChange}. */
    public ChangeProposalResult proposeKnowledgeBaseChange(
            UUID environmentId, UUID kbId, KnowledgeBaseChangeInput input, String baseBlobSha, String actorPrincipalId) {
        return knowledgeBases.proposeKnowledgeBaseChange(environmentId, kbId, input, baseBlobSha, actorPrincipalId);
    }

    /** See {@link KnowledgeBaseDefinitionWriter#deleteKnowledgeBase}. */
    public ChangeProposalResult deleteKnowledgeBase(UUID environmentId, UUID kbId, String actorPrincipalId) {
        return knowledgeBases.deleteKnowledgeBase(environmentId, kbId, actorPrincipalId);
    }

    /** See {@link KnowledgeBaseSourcesWriter#proposeKnowledgeBaseSourcesChange}. */
    public ChangeProposalResult proposeKnowledgeBaseSourcesChange(UUID kbId, List<ParsedKbSource> desired,
                                                                  String actorPrincipalId, Runnable applyRows) {
        return knowledgeBaseSources.proposeKnowledgeBaseSourcesChange(kbId, desired, actorPrincipalId, applyRows);
    }

    // ------------------------------------------------------------------ functions (docs/functions.md)

    /** See {@link FunctionDefinitionWriter#proposeNewFunction}. */
    public NewEntityResult proposeNewFunction(UUID environmentId, JsonNode definition, String actorPrincipalId) {
        return functions.proposeNewFunction(environmentId, definition, actorPrincipalId);
    }

    /** See {@link FunctionDefinitionWriter#proposeFunctionChange}. */
    public ChangeProposalResult proposeFunctionChange(
            UUID environmentId, UUID functionId, JsonNode definition, String baseBlobSha, String actorPrincipalId) {
        return functions.proposeFunctionChange(environmentId, functionId, definition, baseBlobSha, actorPrincipalId);
    }

    /** See {@link FunctionDefinitionWriter#deleteFunction}. */
    public ChangeProposalResult deleteFunction(UUID environmentId, UUID functionId, String actorPrincipalId) {
        return functions.deleteFunction(environmentId, functionId, actorPrincipalId);
    }

    // ------------------------------------------------------------------ rendering

    /**
     * The files an environment's tool, knowledge-base, function and agent rows serialize to — exactly
     * what a UI save of each would write (path → content). Used to initialise a gitless environment's
     * virtual repository from rows written before it existed ({@code GitlessRepositoryBackfill}).
     */
    public Map<String, String> renderDefinitionFiles(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>();
        files.putAll(tools.renderFiles(environmentId));
        files.putAll(knowledgeBases.renderFiles(environmentId));
        files.putAll(functions.renderFiles(environmentId));
        files.putAll(agents.renderFiles(environmentId));
        return files;
    }
}
