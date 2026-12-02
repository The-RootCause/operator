package com.platform.application.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.authz.AgentAuthorizationService;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.application.knowledge.QueryTransformService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.application.modelconnection.ModelRoleDefaults;
import com.platform.domain.Agent;
import com.platform.domain.KnowledgeBase;
import com.platform.domain.ModelConfig;
import com.platform.domain.Tool;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.assembly.AgentAssembler;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.DelegatableChild;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.assembly.SubagentDelegationRequest;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.RetrievalRuntimeOptions;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentKnowledgeBaseLinkEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.mapper.KnowledgeBaseMapper;
import com.platform.persistence.jpa.mapper.ToolMapper;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the {@link AssemblyRequest} an agent hop (or a delegated subagent, or a model-connection
 * draft test) runs with: the agent, its model config and decrypted key, granted tools with their
 * grant constraints, linked knowledge bases with their embedding models and retrievers, delegatable
 * children, chat memory and the hop's routing.
 *
 * <ul>
 *   <li>Embedding models for knowledge-base retrieval are built via the shared {@code
 *       EmbeddingModelFactory} — the same factory {@code KnowledgeIngestionService} uses to embed
 *       a KB's documents at reindex time (see that interface's javadoc for full provider
 *       coverage: {@code OPENAI}/{@code OLLAMA}/{@code OPENAI_COMPATIBLE}/{@code AZURE_OPENAI} are
 *       real; only {@code ANTHROPIC} (no embeddings API) and {@code BEDROCK} are not). This method
 *       used to carry its own independent, OPENAI/OLLAMA-only copy of that provider switch —
 *       with the result that a KB using an Azure embedding model would ingest/reindex correctly but
 *       silently produce zero retrieval at actual chat time, no error anywhere, since this
 *       duplicate predated (and was never updated alongside) the factory's Azure support. A
 *       knowledge base whose embedding model still can't be resolved (a genuinely unsupported
 *       provider, or a build failure — now logged, see {@code buildEmbeddingModel}'s own javadoc)
 *       is skipped for that turn, exactly as {@code AgentAssemblerImpl} already tolerates.
 *   <li>Delegated (subagent) turns get a fresh, short chat memory rather than sharing/loading the
 *       parent conversation's persisted history — subagents don't have their own
 *       {@code conversations} row in this pass, so there is nothing to load from.
 * </ul>
 */
@Component
public class TurnContextAssembler {

    private static final Logger log = LoggerFactory.getLogger(TurnContextAssembler.class);

    private static final int CHAT_MEMORY_MAX_MESSAGES = 20;
    private static final int DELEGATION_CHAT_MEMORY_MAX_MESSAGES = 10;

    /**
     * Synthetic, neutral user turn put in front of a chat memory that would otherwise start with an
     * assistant message (a {@code conversation.started} opening message): providers that require the
     * first non-system message to be a user message keep working. Never persisted, so never shown in
     * transcripts.
     */
    static final String CONVERSATION_OPENED_MARKER = "[conversation opened]";

    private final AgentRepository agentRepository;
    private final AgentMapper agentMapper;
    private final ModelConfigRepository modelConfigRepository;
    private final ToolRepository toolRepository;
    private final ToolMapper toolMapper;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository;
    private final AgentToolGrantRepository agentToolGrantRepository;
    private final AgentAuthorizationService agentAuthorizationService;
    private final EmbeddingModelFactory embeddingModelFactory;
    private final AgentAssembler agentAssembler;
    private final ConversationMessageRepository conversationMessageRepository;
    private final EnvironmentRepository environmentRepository;
    private final DataSource dataSource;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final ModelCredentialResolver modelCredentialResolver;
    private final ObjectMapper objectMapper;
    /** runtime.retrieval.queryTransform's rewriter (docs/retrieval.md); may be absent. */
    private final ObjectProvider<QueryTransformService> queryTransformService;

    public TurnContextAssembler(
            AgentRepository agentRepository,
            AgentMapper agentMapper,
            ModelConfigRepository modelConfigRepository,
            ToolRepository toolRepository,
            ToolMapper toolMapper,
            KnowledgeBaseRepository knowledgeBaseRepository,
            KnowledgeBaseMapper knowledgeBaseMapper,
            AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository,
            AgentToolGrantRepository agentToolGrantRepository,
            AgentAuthorizationService agentAuthorizationService,
            EmbeddingModelFactory embeddingModelFactory,
            AgentAssembler agentAssembler,
            ConversationMessageRepository conversationMessageRepository,
            EnvironmentRepository environmentRepository,
            DataSource dataSource,
            KnowledgeRetrievalService knowledgeRetrievalService,
            ModelCredentialResolver modelCredentialResolver,
            ObjectMapper objectMapper,
            ObjectProvider<QueryTransformService> queryTransformService) {
        this.agentRepository = agentRepository;
        this.agentMapper = agentMapper;
        this.modelConfigRepository = modelConfigRepository;
        this.toolRepository = toolRepository;
        this.toolMapper = toolMapper;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.agentKnowledgeBaseLinkRepository = agentKnowledgeBaseLinkRepository;
        this.agentToolGrantRepository = agentToolGrantRepository;
        this.agentAuthorizationService = agentAuthorizationService;
        this.embeddingModelFactory = embeddingModelFactory;
        this.agentAssembler = agentAssembler;
        this.conversationMessageRepository = conversationMessageRepository;
        this.environmentRepository = environmentRepository;
        this.dataSource = dataSource;
        this.knowledgeRetrievalService = knowledgeRetrievalService;
        this.modelCredentialResolver = modelCredentialResolver;
        this.objectMapper = objectMapper;
        this.queryTransformService = queryTransformService;
    }

    /**
     * Draft-test entry point for language-model connections — see
     * {@link ChatExecutionService#buildDraftAssemblyRequest}.
     */
    AssemblyRequest buildDraftAssemblyRequest(UUID agentId, String prompt, ModelConfig draftModel, String decryptedApiKey) {
        ExecutionContext context = new ExecutionContext(Map.of("message", TextNode.valueOf(prompt == null ? "" : prompt)));
        return buildAssemblyRequest(agentId, context, null, false, draftModel, decryptedApiKey);
    }

    /**
     * One top-level hop's request: loaded history (minus {@code excludedMessageIds}, this turn's own
     * rows) and the hop's {@code routing}.
     */
    AssemblyRequest buildHopRequest(UUID agentId, ExecutionContext executionContext, UUID conversationId,
                                    TurnRouting routing, Set<UUID> excludedMessageIds) {
        return buildAssemblyRequest(agentId, executionContext, conversationId, true, null, null,
                routing, excludedMessageIds);
    }

    /**
     * Assembles a live {@link Assistant} for {@code agentId} by building its {@link AssemblyRequest}
     * and handing it straight to {@link AgentAssembler#assemble}. Used only for subagent
     * delegation ({@code loadHistory=false}) — the top-level turn instead calls
     * {@link #buildHopRequest} and hands the raw request to
     * {@link ModelFallbackRetryExecutor}, which rebuilds an {@link Assistant} itself per attempt
     * against whichever model in the fallback chain is currently being tried (see that class's
     * javadoc). Subagent delegation deliberately has no retry/fallback of its own — the
     * fallback-model-chains feature is scoped to "the primary LLM call for a conversation turn"
     * (the top-level agent's model), not every nested delegated call; a delegated child's failure
     * already surfaces, sanitized, as a tool-execution error via {@code DelegatingSubagentTool}.
     */
    private Assistant assembleAssistant(UUID agentId, ExecutionContext executionContext, UUID conversationId,
                                        boolean loadHistory) {
        return agentAssembler.assemble(buildAssemblyRequest(agentId, executionContext, conversationId, loadHistory));
    }

    /**
     * The project's DEFAULT_CHAT model for an agent saved without one, e.g. the main agent that
     * project creation provisions before any language model is connected. {@code null} if none.
     */
    private UUID projectDefaultChatModel(UUID environmentId) {
        if (environmentId == null) {
            return null;
        }
        return environmentRepository.findById(environmentId)
                .flatMap(environment -> new ModelRoleDefaults(modelConfigRepository)
                        .defaultChatModelConfigId(environment.getProjectId()))
                .orElse(null);
    }

    private AssemblyRequest buildAssemblyRequest(UUID agentId, ExecutionContext executionContext, UUID conversationId,
                                                 boolean loadHistory) {
        return buildAssemblyRequest(agentId, executionContext, conversationId, loadHistory, null, null);
    }

    private AssemblyRequest buildAssemblyRequest(UUID agentId, ExecutionContext executionContext, UUID conversationId,
                                                 boolean loadHistory, ModelConfig modelOverride, String keyOverride) {
        return buildAssemblyRequest(agentId, executionContext, conversationId, loadHistory, modelOverride, keyOverride,
                null, Set.of());
    }

    /**
     * Resolves everything an {@link AssemblyRequest} needs for {@code agentId} — model config,
     * granted tools, knowledge bases, delegatable children, chat memory — without yet building the
     * live {@link Assistant}. Split out from {@link #assembleAssistant} so the top-level turn
     * ({@link HopLoopRunner}) can hand the raw request to {@link ModelFallbackRetryExecutor}, which
     * needs to rebuild a fresh {@link Assistant} per attempt against a different {@code ModelConfig}
     * each time a fallback kicks in (via {@link AssemblyRequest#withModel}) — it can't just be
     * handed one already-built {@code Assistant} wired to one fixed model.
     */
    private AssemblyRequest buildAssemblyRequest(UUID agentId, ExecutionContext executionContext, UUID conversationId,
                                                 boolean loadHistory, ModelConfig modelOverride, String keyOverride,
                                                 TurnRouting routing, Set<UUID> excludedMessageIds) {
        AgentEntity agentEntity = agentRepository.findById(agentId)
                .orElseThrow(() -> new IllegalArgumentException("Agent not found: " + agentId));
        Agent agent = agentMapper.toDomain(agentEntity);
        boolean directTool = AgentRuntimeOptions.lenient(agent.runtime()).isDirectTool();

        ModelConfig modelConfig;
        String decryptedApiKey;
        if (directTool && modelOverride == null) {
            // runtime.directTool: scripted, zero-token model (DirectToolChatModel) — no model config needed.
            modelConfig = null;
            decryptedApiKey = "";
        } else if (modelOverride != null) {
            modelConfig = modelOverride;
            decryptedApiKey = keyOverride == null ? "" : keyOverride;
        } else {
            UUID modelConfigId = agent.modelConfigId() != null
                    ? agent.modelConfigId()
                    : projectDefaultChatModel(agent.environmentId());
            if (modelConfigId == null) {
                // Typical fresh install: the main agent was auto-provisioned before any language
                // model was connected. Say so instead of failing on a null id.
                throw new IllegalStateException("Agent " + agentEntity.getSlug()
                        + " has no model, and the project has no default chat model. Connect a language"
                        + " model under Models & data and set it as the default for agents.");
            }
            ModelConfigEntity modelConfigEntity = modelConfigRepository.findById(modelConfigId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Agent " + agentId + " has no resolvable model config (modelConfigId="
                                    + modelConfigId + ")"));
            modelConfig = toDomainModelConfig(modelConfigEntity);
            // Per-environment key (language-model connections resolve secrets.X in the agent's own
            // environment; legacy configs still decrypt their api_keys row) — see ModelCredentialResolver.
            decryptedApiKey = modelCredentialResolver.resolveApiKey(modelConfigEntity, agent.environmentId());
        }

        // Fetched directly (not via agentAuthorizationService.grantedToolIds, which this method used
        // to call) so both the granted-tool-id set AND each grant's own constraints (descriptionOverride
        // / paramBindings) come from a single query rather than two.
        List<AgentToolGrantEntity> grants = agentToolGrantRepository.findById_AgentId(agentId);
        Set<UUID> grantedToolIds = grants.stream()
                .map(grant -> grant.getId().getToolId())
                .collect(Collectors.toUnmodifiableSet());
        // Plain HashMap + forEach, not Collectors.toMap(...) — a grant's constraints is legitimately
        // null for a plain grant that never had an override set, and Collectors.toMap's default
        // merge-based implementation throws NullPointerException on a null value (Map.merge's own
        // contract) — see AgentToolGrantService.listGrantedTools, which hit this same gotcha.
        Map<UUID, AssemblyRequest.GrantConstraints> grantConstraintsByToolId = new HashMap<>();
        grants.forEach(grant -> {
            JsonNode constraints = grant.getConstraints();
            String descriptionOverride = constraints != null && constraints.hasNonNull("descriptionOverride")
                    ? constraints.get("descriptionOverride").asText(null)
                    : null;
            JsonNode paramBindings = constraints != null && constraints.hasNonNull("paramBindings")
                    ? constraints.get("paramBindings")
                    : objectMapper.createObjectNode();
            grantConstraintsByToolId.put(grant.getId().getToolId(),
                    new AssemblyRequest.GrantConstraints(descriptionOverride, paramBindings));
        });
        List<Tool> grantedTools = grantedToolIds.stream()
                .map(toolRepository::findById)
                .flatMap(Optional::stream)
                .map(toolMapper::toDomain)
                .toList();

        List<AgentKnowledgeBaseLinkEntity> kbLinks = agentKnowledgeBaseLinkRepository.findById_AgentId(agentId);
        List<KnowledgeBase> allLinkedKnowledgeBases = kbLinks.stream()
                .map(link -> knowledgeBaseRepository.findById(link.getId().getKnowledgeBaseId()))
                .flatMap(Optional::stream)
                .map(knowledgeBaseMapper::toDomain)
                .toList();
        Map<UUID, EmbeddingModel> embeddingModels = buildEmbeddingModels(allLinkedKnowledgeBases);
        Map<UUID, ContentRetriever> knowledgeRetrievers = new HashMap<>();
        Set<UUID> unusableKbIds = new HashSet<>();
        RetrievalRuntimeOptions retrievalOptions = AgentRuntimeOptions.lenient(agent.runtime()).retrieval();
        buildKnowledgeRetrievers(kbLinks, embeddingModels, knowledgeRetrievers, unusableKbIds, retrievalOptions);
        List<KnowledgeBase> linkedKnowledgeBases = allLinkedKnowledgeBases.stream()
                .filter(kb -> !unusableKbIds.contains(kb.id()))
                .toList();

        List<DelegatableChild> delegatableChildren = agentAuthorizationService.delegatableChildrenFor(agentId);

        ChatMemory chatMemory = loadHistory
                ? loadChatMemory(conversationId, excludedMessageIds)
                : MessageWindowChatMemory.withMaxMessages(DELEGATION_CHAT_MEMORY_MAX_MESSAGES);

        Function<SubagentDelegationRequest, Assistant> subagentDelegate =
                delegationRequest -> assembleAssistant(
                        delegationRequest.childAgentId(), delegationRequest.executionContext(), conversationId, false);

        AssemblyRequest request = new AssemblyRequest(
                agent,
                modelConfig,
                decryptedApiKey,
                grantedTools,
                linkedKnowledgeBases,
                embeddingModels,
                dataSource,
                chatMemory,
                delegatableChildren,
                subagentDelegate,
                executionContext,
                // The real conversations.id — reused as-is for a delegated subagent turn too (see
                // this class's javadoc: subagents share the parent's conversation, just with a
                // fresh in-memory ChatMemory rather than loaded history), so a JS tool a subagent
                // calls still reads/writes the same conversation_state rows a top-level tool call
                // would.
                conversationId,
                grantConstraintsByToolId,
                knowledgeRetrievers,
                routing, null);
        return withAgentQueryTransform(request, retrievalOptions, directTool, !knowledgeRetrievers.isEmpty(),
                queryTransformService == null ? null : queryTransformService.getIfAvailable());
    }

    /**
     * {@code runtime.retrieval.queryTransform} (docs/retrieval.md): when on, and the agent retrieves, the
     * request carries the contextual rewriter (named model, else the project's utility model) in place
     * of the default compressing transformer. No usable model, or any failure building it, keeps the
     * default (fail open); the rewrite itself fails open at query time too.
     */
    static AssemblyRequest withAgentQueryTransform(AssemblyRequest request, RetrievalRuntimeOptions options,
                                                   boolean directTool, boolean retrieves,
                                                   QueryTransformService transforms) {
        if (options == null || !options.queryTransformEnabled() || directTool || !retrieves || transforms == null) {
            return request;
        }
        var queryTransform = options.queryTransform();
        try {
            return transforms.contextualRewriter(request.agent().environmentId(), queryTransform.modelConfig(),
                            queryTransform.historyTurns())
                    .map(request::withQueryTransformer)
                    .orElse(request);
        } catch (RuntimeException e) {
            log.warn("Query rewrite unavailable for agent {} — using the default: {}", request.agent().slug(), e.toString());
            return request;
        }
    }

    /**
     * Builds each linked KB's retriever from its vector store connection and its effective
     * retrieval settings, resolved agent grant override → KB → defaults (see
     * {@code RetrievalSettingsResolver}), wrapped with re-ranking when a re-ranker applies. A KB that
     * can't be wired (unreachable store, deleted re-ranker, ...) is logged and dropped from this
     * turn — never fails the turn — same rule as an unbuildable embedding model.
     */
    private void buildKnowledgeRetrievers(List<AgentKnowledgeBaseLinkEntity> links, Map<UUID, EmbeddingModel> embeddingModels,
                                          Map<UUID, ContentRetriever> out, Set<UUID> unusable,
                                          RetrievalRuntimeOptions agentRetrieval) {
        for (AgentKnowledgeBaseLinkEntity link : links) {
            UUID kbId = link.getId().getKnowledgeBaseId();
            EmbeddingModel embeddingModel = embeddingModels.get(kbId);
            if (embeddingModel == null) {
                continue;
            }
            knowledgeBaseRepository.findById(kbId).ifPresent(kb -> {
                try {
                    // agent grant override > agent runtime.retrieval > KB (docs/retrieval.md)
                    var settings = knowledgeRetrievalService.settings(kb, link.getRetrievalOverride(), agentRetrieval);
                    ContentRetriever retriever = knowledgeRetrievalService.retriever(kb, embeddingModel, settings);
                    if (retriever != null) {
                        out.put(kbId, retriever);
                    }
                } catch (RuntimeException e) {
                    log.warn("Could not build retriever for knowledge base {} — skipping it for this turn: {}", kbId, e.toString());
                    unusable.add(kbId);
                }
            });
        }
    }

    private ChatMemory loadChatMemory(UUID conversationId, Set<UUID> excludedMessageIds) {
        List<ChatMessage> history = new ArrayList<>();
        ChatMemory collector = new ChatMemory() {
            @Override
            public Object id() {
                return conversationId;
            }

            @Override
            public void add(ChatMessage message) {
                history.add(message);
            }

            @Override
            public List<ChatMessage> messages() {
                return history;
            }

            @Override
            public void clear() {
                history.clear();
            }
        };
        collectHistory(collector, conversationId, excludedMessageIds);
        return windowedMemory(history);
    }

    /**
     * The last {@code CHAT_MEMORY_MAX_MESSAGES - 1} history messages (one slot is the system
     * message's); when the window starts with an
     * assistant message, {@link #CONVERSATION_OPENED_MARKER} is put in front (taking one slot).
     */
    static ChatMemory windowedMemory(List<ChatMessage> history) {
        ChatMemory memory = MessageWindowChatMemory.withMaxMessages(CHAT_MEMORY_MAX_MESSAGES);
        // One slot stays free for the system message AiServices adds, so the window never evicts the marker.
        int budget = CHAT_MEMORY_MAX_MESSAGES - 1;
        int from = Math.max(0, history.size() - budget);
        if (from < history.size() && history.get(from) instanceof AiMessage) {
            from = Math.max(0, history.size() - (budget - 1));
            if (history.get(from) instanceof AiMessage) {
                memory.add(UserMessage.from(CONVERSATION_OPENED_MARKER));
            }
        }
        for (int i = from; i < history.size(); i++) {
            memory.add(history.get(i));
        }
        return memory;
    }

    private void collectHistory(ChatMemory memory, UUID conversationId, Set<UUID> excludedMessageIds) {
        List<ConversationMessageEntity> priorMessages =
                conversationMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
        for (ConversationMessageEntity message : priorMessages) {
            if (excludedMessageIds != null && message.getId() != null && excludedMessageIds.contains(message.getId())) {
                continue; // this turn's own rows (a later hop answers the same user message)
            }
            if ("user".equals(message.getRole())) {
                // A V4 file turn stores what the model actually saw (user text + extracted
                // attachment text) as metadata.modelInput, so follow-up turns keep that context.
                JsonNode modelInput = message.getMetadata() == null ? null : message.getMetadata().get("modelInput");
                memory.add(UserMessage.from(modelInput != null && modelInput.isTextual()
                        ? modelInput.asText() : message.getContent()));
            } else if ("assistant".equals(message.getRole())) {
                memory.add(AiMessage.from(message.getContent()));
            } else if (HumanHandoffService.ROLE_HUMAN_AGENT.equals(message.getRole())
                    && message.getContent() != null) {
                // After a handoff the AI should know what the human agent told the user.
                JsonNode agent = message.getMetadata() == null ? null : message.getMetadata().path("humanAgent").get("name");
                String who = agent != null && agent.isTextual() ? agent.asText() : "human agent";
                memory.add(AiMessage.from("[" + who + " (human agent)]: " + message.getContent()));
            }
        }
    }

    private Map<UUID, EmbeddingModel> buildEmbeddingModels(List<KnowledgeBase> knowledgeBases) {
        Map<UUID, EmbeddingModel> result = new HashMap<>();
        for (KnowledgeBase knowledgeBase : knowledgeBases) {
            if (knowledgeBase.embeddingModelConfigId() == null) {
                continue;
            }
            modelConfigRepository.findById(knowledgeBase.embeddingModelConfigId()).ifPresent(modelConfigEntity -> {
                EmbeddingModel embeddingModel = buildEmbeddingModel(modelConfigEntity, knowledgeBase.environmentId());
                if (embeddingModel != null) {
                    result.put(knowledgeBase.id(), embeddingModel);
                }
            });
        }
        return result;
    }

    /**
     * Delegates to the shared {@link EmbeddingModelFactory} — the same one {@code
     * KnowledgeIngestionService} already uses to actually embed a KB's documents on reindex. This
     * method used to be its own private, independently-maintained copy of that provider switch,
     * supporting only {@code OPENAI}/{@code OLLAMA} and silently returning {@code null} (the caller
     * then silently drops the knowledge base from this turn's retrieval, no error/log/trace of any
     * kind) for every other provider — including {@code AZURE_OPENAI} even after {@code
     * EmbeddingModelFactoryImpl} gained real Azure support, since that fix never touched this
     * duplicate. The symptom: a KB embedded fine at ingest/reindex time (real Azure call, real
     * pgvector rows, real {@code embeddingDimension} persisted) but produced zero retrieval at chat
     * time, with no error anywhere — the model just answered as if it had never seen the knowledge
     * base at all. A build failure here (unsupported provider, bad credentials) is now logged
     * (previously silent) and still degrades to "skip this KB for this turn" rather than failing
     * the whole turn — a knowledge base misconfiguration should never break an agent's other
     * capabilities.
     */
    private EmbeddingModel buildEmbeddingModel(ModelConfigEntity modelConfigEntity, UUID environmentId) {
        try {
            String apiKey = modelCredentialResolver.resolveApiKey(modelConfigEntity, environmentId);
            return embeddingModelFactory.createEmbeddingModel(toDomainModelConfig(modelConfigEntity), apiKey);
        } catch (RuntimeException e) {
            log.warn("Could not build embedding model {} (provider {}) for knowledge base retrieval — skipping this "
                            + "knowledge base for this turn.",
                    modelConfigEntity.getId(), modelConfigEntity.getProvider(), e);
            return null;
        }
    }

    private static ModelConfig toDomainModelConfig(ModelConfigEntity entity) {
        return new ModelConfig(
                entity.getId(),
                entity.getProjectId(),
                entity.getProvider(),
                entity.getModelName(),
                entity.getParams(),
                entity.getApiKeyId(),
                entity.getFallbackModelConfigId(),
                entity.getMaxRetries(),
                entity.getRetryInitialDelayMs(),
                entity.getRetryBackoffMultiplier());
    }
}
