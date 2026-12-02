package com.platform.application.gitwrite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.agent.AgentRelations;
import com.platform.application.agent.AgentRelationsService;
import com.platform.application.agent.ModelConfigRefResolver;
import com.platform.application.agent.RuntimeOptionsInput;
import com.platform.application.gitwrite.DefinitionWriteService.Target;
import com.platform.application.gitwrite.GitChangeProposalService.AgentChangeInput;
import com.platform.application.gitwrite.GitChangeProposalService.NewAgentInput;
import com.platform.application.gitwrite.GitChangeProposalService.NewEntityResult;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.modelconnection.ModelRoleDefaults;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.SyncStatus;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.SkillRepository;
import com.platform.sync.ParsedAgent;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Agents ({@code agents/<slug>/agent.yaml}) through the shared write path
 * ({@link DefinitionWriteService}): create, change, delete, and the agent.yaml rendering every agent
 * write uses (fields + the stored relations, never empty lists — {@link AgentRelationsService}).
 * Relation-only edits are {@link AgentRelationsWriter}.
 *
 * <p>Optional collaborators (absent in plain unit tests): {@link ModelRoleDefaults} (an agent created
 * without a model gets the project's DEFAULT_CHAT model), {@link ModelConfigRefResolver} (runtime
 * option model references), {@link SkillRepository} ({@code runtime.skills} check) and
 * {@link AgentRelationsService} (without it relations serialize empty, keeping
 * {@code allow_human_handoff}).
 */
@Service
public class AgentDefinitionWriter {

    private final AgentRepository agentRepository;
    private final ConversationRepository conversationRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final YamlEntitySerializer yamlEntitySerializer;
    private final ObjectMapper objectMapper;
    private final DefinitionWriteService writes;
    private final DefinitionModelRefs modelRefs;
    private final ObjectProvider<ModelRoleDefaults> modelRoleDefaults;
    private final ObjectProvider<ModelConfigRefResolver> modelConfigRefResolver;
    private final ObjectProvider<SkillRepository> skillRepository;
    private final ObjectProvider<AgentRelationsService> agentRelationsService;

    AgentDefinitionWriter(AgentRepository agentRepository, ConversationRepository conversationRepository,
                          ModelConfigRepository modelConfigRepository, YamlEntitySerializer yamlEntitySerializer,
                          ObjectMapper objectMapper, DefinitionWriteService writes, DefinitionModelRefs modelRefs,
                          ObjectProvider<ModelRoleDefaults> modelRoleDefaults,
                          ObjectProvider<ModelConfigRefResolver> modelConfigRefResolver,
                          ObjectProvider<SkillRepository> skillRepository,
                          ObjectProvider<AgentRelationsService> agentRelationsService) {
        this.agentRepository = agentRepository;
        this.conversationRepository = conversationRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.yamlEntitySerializer = yamlEntitySerializer;
        this.objectMapper = objectMapper;
        this.writes = writes;
        this.modelRefs = modelRefs;
        this.modelRoleDefaults = modelRoleDefaults;
        this.modelConfigRefResolver = modelConfigRefResolver;
        this.skillRepository = skillRepository;
        this.agentRelationsService = agentRelationsService;
    }

    /**
     * Creates a brand-new agent: inserts a {@code DIRTY}-status {@link AgentEntity} row first (so
     * the DB, not the git write, is the source of the generated {@code id} and slug-uniqueness
     * check), then writes {@code agents/<slug>/agent.yaml} with {@code baseBlobSha=null} (the same
     * signal {@code GitWriteService.proposeChange} already treats as "this file must not exist yet").
     * If the write doesn't land (e.g. a race lost to {@code STALE_BASE}, or a thrown exception), the
     * just-inserted row is deleted rather than left as an orphan pointing at a nonexistent file.
     */
    public NewEntityResult proposeNewAgent(UUID environmentId, NewAgentInput input, String actorPrincipalId) {
        Target target = writes.target(environmentId);
        ProjectEntity project = target.project();
        // Language-model connections: an agent created without a model gets the project's
        // DEFAULT_CHAT model (this also covers the auto-provisioned Oracle agent).
        ModelRoleDefaults defaults = modelRoleDefaults.getIfAvailable();
        if ((input.modelConfigRef() == null || input.modelConfigRef().isBlank()) && defaults != null) {
            UUID defaultChat = defaults.defaultChatModelConfigId(project.getId()).orElse(null);
            if (defaultChat != null) {
                input = new NewAgentInput(input.name(), input.description(), input.instructionsText(),
                        defaultChat.toString(), input.toolRefs(), input.knowledgeBaseRefs(),
                        input.sharedInstructionsText(), input.guardrailsText(), input.runtime());
            }
        }

        requireAgentName(input.name());
        UUID modelConfigId = modelRefs.id(project.getId(), input.modelConfigRef(), "modelConfigRef");
        requireChatCapableModel(modelConfigId);
        // Model references (slug or id) resolve to ids before validation: the parsers take ids only.
        JsonNode newRuntime = RuntimeOptionsInput.canonicalOrThrow(
                RuntimeOptionsInput.resolveModelRefs(input.runtime(), project.getId(), modelConfigRefResolver.getIfAvailable()));
        requireKnownSkills(environmentId, input.runtime() == null ? null : newRuntime);
        String newShared = RuntimeOptionsInput.resolveText(null, input.sharedInstructionsText());
        String newGuardrails = RuntimeOptionsInput.resolveText(null, input.guardrailsText());
        String slug = DefinitionWriteService.slugify(input.name());
        if (agentRepository.findByEnvironmentIdAndSlug(environmentId, slug).isPresent()) {
            throw new IllegalArgumentException("An agent named '" + input.name() + "' already exists in this environment");
        }
        String filePath = DefinitionKinds.AGENT.filePath(slug);
        Instant now = Instant.now();

        // modelConfigRef and the routing/runtime fields are set on the row directly, so it's
        // immediately consistent with what's about to be written, rather than null until a
        // webhook-driven resync happens to fire (none is guaranteed, e.g. local Gitea dev).
        AgentEntity saved = agentRepository.save(AgentEntity.builder()
                .environmentId(environmentId)
                .slug(slug)
                .filePath(filePath)
                .name(input.name())
                .description(input.description())
                .instructionsText(input.instructionsText())
                .sharedInstructionsText(newShared)
                .guardrailsText(newGuardrails)
                .runtimeOptions(newRuntime)
                .modelConfigId(modelConfigId)
                .syncStatus(SyncStatus.DIRTY)
                .createdAt(now)
                .updatedAt(now)
                .build());

        AgentRelations newRelations;
        try {
            newRelations = withInputRefs(environmentId, AgentRelations.EMPTY, input.toolRefs(), input.knowledgeBaseRefs());
        } catch (RuntimeException e) {
            agentRepository.deleteById(saved.getId());
            throw e;
        }
        String yamlContent = agentYaml(saved.getId(), saved.getSlug(), filePath, input.name(), input.description(),
                input.instructionsText(), modelRefs.yamlRef(saved.getModelConfigId()), newShared, newGuardrails, newRuntime,
                newRelations);

        ChangeProposalResult result = writes.create(target, DefinitionRow.of(saved, agentRepository), filePath, yamlContent,
                "Create agent " + slug + " via platform UI", actorPrincipalId, "agent", saved.getId());
        if (result instanceof ChangeProposalResult.DirectCommit) {
            // The join rows exist only once the agent's file is live (a PR's relations land on merge).
            applyRelations(saved, newRelations);
        }
        return new NewEntityResult(saved.getId(), result);
    }

    /**
     * Full replacement of an agent's definition. {@code sharedInstructionsText}/{@code guardrailsText}/
     * {@code runtime} absent keep the current values; relations are serialized from the database
     * (never emptied by an edit that doesn't mention them) and {@code toolRefs}/{@code knowledgeBaseRefs},
     * when sent, replace those sets. The environment's main (Oracle) agent can't be renamed.
     */
    public ChangeProposalResult proposeAgentChange(
            UUID environmentId, UUID agentId, AgentChangeInput input, String baseBlobSha, String actorPrincipalId) {
        AgentEntity agent = agentRepository.findById(agentId)
                .filter(a -> a.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Agent not found in environment: " + agentId));
        Target target = writes.target(environmentId);
        EnvironmentEntity environment = target.environment();
        ProjectEntity project = target.project();

        // PUT .../changes is a full replacement of the agent's definition, not a partial update --
        // a missing name used to fall through to the NOT NULL column and surface as a misleading
        // 409 "conflicts with existing data". Reject it up front as the 400 it is.
        requireAgentName(input.name());
        // Validated before either branch, so a bad/embedding-only model never reaches git either.
        UUID modelConfigId = modelRefs.id(project.getId(), input.modelConfigRef(), "modelConfigRef");
        requireChatCapableModel(modelConfigId);
        // Oracle invariant: the environment's designated main agent is non-renameable — its slug
        // (derived from name) is how MainAgentProvisioner re-identifies/adopts it. Deleting it is
        // refused separately (deleteAgent).
        if (environment.getMainAgentId() != null && environment.getMainAgentId().equals(agent.getId())
                && !Objects.equals(input.name(), agent.getName())) {
            throw new IllegalArgumentException(
                    "Cannot rename this environment's main (Oracle) agent — its name is fixed. "
                            + "Description/instructions/model/tool grants/subagent edges/knowledge-base links "
                            + "stay freely editable.");
        }

        // Only a submitted runtime has its model references resolved (slug or id → id, 400 when not a
        // chat model of the project); an untouched stored value is kept as is.
        JsonNode nextRuntime = RuntimeOptionsInput.resolveChange(agent.getRuntimeOptions(),
                RuntimeOptionsInput.resolveModelRefs(input.runtime(), project.getId(), modelConfigRefResolver.getIfAvailable()));
        // Only a runtime block sent with this request is checked: a skill removed from the library
        // later keeps an older agent saveable (it shows as "not found" and is skipped at runtime).
        requireKnownSkills(environmentId, input.runtime() == null ? null : nextRuntime);
        String nextShared = RuntimeOptionsInput.resolveText(agent.getSharedInstructionsText(), input.sharedInstructionsText());
        String nextGuardrails = RuntimeOptionsInput.resolveText(agent.getGuardrailsText(), input.guardrailsText());
        boolean relationsFromInput = input.toolRefs() != null || input.knowledgeBaseRefs() != null;
        AgentRelations nextRelations = withInputRefs(environmentId, relationsOf(agent), input.toolRefs(), input.knowledgeBaseRefs());

        String yamlContent = agentYaml(agent.getId(), agent.getSlug(), agent.getFilePath(), input.name(), input.description(),
                input.instructionsText(), modelRefs.yamlRef(modelConfigId), nextShared, nextGuardrails, nextRuntime, nextRelations);

        JsonNode before = objectMapper.valueToTree(Map.of(
                "name", String.valueOf(agent.getName()),
                "description", String.valueOf(agent.getDescription()),
                "instructionsText", String.valueOf(agent.getInstructionsText())));

        ChangeProposalResult result = writes.write(target, agent.getFilePath(), yamlContent, baseBlobSha,
                "Update agent " + agent.getSlug() + " via platform UI", actorPrincipalId, "agent", agent.getId(), before);

        // Audit #5: a pull request keeps the served definition (and relations); only the pending marker.
        writes.settleChange(DefinitionRow.of(agent, agentRepository), result, () -> {
            agent.setName(input.name());
            agent.setDescription(input.description());
            agent.setInstructionsText(input.instructionsText());
            agent.setSharedInstructionsText(nextShared);
            agent.setGuardrailsText(nextGuardrails);
            agent.setRuntimeOptions(nextRuntime);
            agent.setModelConfigId(modelConfigId);
        });
        if (result instanceof ChangeProposalResult.DirectCommit && relationsFromInput) {
            applyRelations(agent, nextRelations);
        }
        return result;
    }

    /**
     * Deletes an agent: removes {@code agents/<slug>/agent.yaml} (direct commit or pull request), then
     * the row, only once the delete landed as a commit (a pull request keeps the row, pending). A
     * {@code StaleBase} result leaves both untouched and notifies the conflict port.
     *
     * <p><b>Oracle guard, checked first, before any write</b>: an environment's designated main agent
     * ({@code EnvironmentEntity.mainAgentId}) can never be deleted — it is the environment's
     * always-present entry point (see {@link #proposeAgentChange}'s rename guard and
     * {@code EnvironmentService.setMainAgent}'s clear guard).
     *
     * <p><b>Cascade</b>: every FK referencing {@code agents.id} is {@code ON DELETE CASCADE} except
     * {@code environments.main_agent_id} ({@code ON DELETE SET NULL}),
     * so deleting the row cleans up {@code agent_tool_grants}, {@code agent_subagent_edges},
     * {@code agent_knowledge_base_links} and {@code agent_execution_traces}. {@code conversations.agent_id}
     * is also {@code ON DELETE CASCADE}, so the agent's whole conversation history goes too; the audit
     * {@code before} payload carries that conversation count (the same count
     * {@code AgentQueryService.countAgentConversations} exposes as a precheck).
     */
    public ChangeProposalResult deleteAgent(UUID environmentId, UUID agentId, String actorPrincipalId) {
        AgentEntity agent = agentRepository.findById(agentId)
                .filter(a -> a.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new IllegalArgumentException("Agent not found in environment: " + agentId));
        Target target = writes.target(environmentId);
        EnvironmentEntity environment = target.environment();

        if (environment.getMainAgentId() != null && environment.getMainAgentId().equals(agent.getId())) {
            throw new IllegalArgumentException(
                    "Cannot delete this environment's main (Oracle) agent — it is the environment's "
                            + "always-present entry point and is permanent once set.");
        }

        long conversationCount = conversationRepository.countByAgentId(agentId);
        JsonNode before = objectMapper.valueToTree(Map.of(
                "slug", agent.getSlug(),
                "name", String.valueOf(agent.getName()),
                "conversationCount", conversationCount));

        // Audit #5: on a pull request the agent (and its conversations) stay until the deletion merges.
        return writes.delete(target, DefinitionRow.of(agent, agentRepository), agent.getFilePath(), agent.getSourceBlobSha(),
                "Delete agent " + agent.getSlug() + " via platform UI", actorPrincipalId, "agent", agentId, before);
    }

    /** agent.yaml of every agent of the environment, exactly as a UI save writes it (path → content). */
    Map<String, String> renderFiles(UUID environmentId) {
        Map<String, String> files = new LinkedHashMap<>();
        for (AgentEntity agent : agentRepository.findByEnvironmentId(environmentId)) {
            files.put(agent.getFilePath(), agentYaml(agent, relationsOf(agent)));
        }
        return files;
    }

    /**
     * {@code runtime.skills}: every library slug must name a skill of the environment — 400 on
     * {@code runtime.skills[i]} (or {@code runtime.skills.items[i]} for the object form) otherwise.
     */
    void requireKnownSkills(UUID environmentId, JsonNode runtime) {
        SkillRepository skills = skillRepository.getIfAvailable();
        if (runtime == null || skills == null) {
            return;
        }
        JsonNode declared = runtime.get("skills");
        if (declared == null || declared.isNull()) {
            return;
        }
        String base = "runtime.skills";
        JsonNode items = declared;
        if (declared.isObject()) {
            items = declared.path("items");
            base = "runtime.skills.items";
        }
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = items.get(i);
            String slug = item.isTextual() ? item.asText()
                    : item.isObject() && item.size() == 1 && item.path("ref").isTextual() ? item.get("ref").asText() : null;
            if (slug != null && skills.findByEnvironmentIdAndSlug(environmentId, slug).isEmpty()) {
                throw new InvalidFieldException(base + "[" + i + "]", "No skill '" + slug + "' in this environment's library");
            }
        }
    }

    // ------------------------------------------------------------------ relations ⇄ agent.yaml

    /** The agent's current relations in git-canonical form. */
    AgentRelations relationsOf(AgentEntity agent) {
        AgentRelationsService relations = agentRelationsService.getIfAvailable();
        return relations == null
                ? AgentRelations.EMPTY.withAllowHumanHandoff(agent.isAllowHumanHandoff())
                : relations.read(agent);
    }

    /** Updates the agent's join rows to {@code relations} (only once its file change is live). */
    void applyRelations(AgentEntity agent, AgentRelations relations) {
        AgentRelationsService service = agentRelationsService.getIfAvailable();
        if (service != null) {
            service.apply(agent, relations);
        }
    }

    private AgentRelations withInputRefs(UUID environmentId, AgentRelations current, List<String> toolRefs, List<String> kbRefs) {
        AgentRelationsService relations = agentRelationsService.getIfAvailable();
        if (relations == null || (toolRefs == null && kbRefs == null)) {
            return current;
        }
        return relations.withRefs(environmentId, current, toolRefs, kbRefs);
    }

    /** agent.yaml of the stored agent with the given relations. */
    String agentYaml(AgentEntity agent, AgentRelations relations) {
        return agentYaml(agent.getId(), agent.getSlug(), agent.getFilePath(), agent.getName(), agent.getDescription(),
                agent.getInstructionsText(), modelRefs.yamlRef(agent.getModelConfigId()), agent.getSharedInstructionsText(),
                agent.getGuardrailsText(), agent.getRuntimeOptions(), relations);
    }

    /** agent.yaml for the given fields and relations (canonical order via {@code YamlEntitySerializer}). */
    private String agentYaml(UUID id, String slug, String filePath, String name, String description, String instructions,
                             String modelRef, String shared, String guardrails, JsonNode runtime, AgentRelations relations) {
        // Model references inside the runtime block are written as slugs, like `model:` (portable refs).
        @SuppressWarnings("unchecked")
        Map<String, Object> runtimeMap = runtime == null || runtime.isNull() || runtime.isEmpty()
                ? null : objectMapper.convertValue(RuntimeOptionsInput.mapModelRefs(runtime, modelRefs::yamlRef), Map.class);
        return yamlEntitySerializer.toYaml(new ParsedAgent(
                id.toString(), filePath, null, slug, name, description, instructions,
                modelRef == null || modelRef.isBlank() ? null : modelRef,
                null, null, null,
                shared == null || shared.isBlank() ? null : shared,
                guardrails == null || guardrails.isBlank() ? null : guardrails,
                runtimeMap,
                relations.tools(), relations.knowledgeBases(), relations.subagents(), relations.allowHumanHandoff()));
    }

    /**
     * An agent's model must be one it can chat with. An embedding-only config (e.g.
     * {@code text-embedding-3-small}) used to be selectable and only failed at the first chat turn.
     * Unknown ids are left for the existing paths to handle (a dangling id behaves as before).
     */
    private void requireChatCapableModel(UUID modelConfigId) {
        if (modelConfigId == null) {
            return;
        }
        modelConfigRepository.findById(modelConfigId)
                .filter(mc -> !ModelConfigQueryService.isChatCapable(mc))
                .ifPresent(mc -> {
                    throw new IllegalArgumentException("Model '" + mc.getModelName()
                            + "' is an embedding model and can't be used for chat; pick a chat model.");
                });
    }

    private static void requireAgentName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
    }
}
