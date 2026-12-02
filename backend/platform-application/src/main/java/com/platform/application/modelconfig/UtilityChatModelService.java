package com.platform.application.modelconfig;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.platform.application.audit.AuditService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.application.validation.InvalidFieldException;
import com.platform.langchain4j.assembly.ChatModelFactory;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.mapper.ModelConfigMapper;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import dev.langchain4j.model.chat.ChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Chat models for platform-side helper calls that aren't an agent turn: the LLM listwise re-ranker,
 * contextual query rewrite and transcript translation (docs/retrieval.md, docs/transcript-translation.md).
 * <ul>
 *   <li>{@link #chatModel} — a named model config, only when it is a chat-capable config of the
 *       environment's project (or platform-wide), with its key resolved for that environment
 *       exactly like a chat turn ({@link ModelCredentialResolver}).</li>
 *   <li>{@link #utilityChatModel} — the project's <b>utility model</b>: the explicit project setting
 *       ({@code projects.utility_model_config_id}, {@code PUT /api/v1/projects/{projectId}/utility-model})
 *       when it is usable in the environment, else the <b>cheapest non-reasoning</b> chat model: ordered
 *       by the registry's approximate list price ({@link ModelCapabilityService#describe}, input + output
 *       USD per 1M tokens; self-hosted = 0), unknown prices last, then by name. Reasoning models
 *       ({@link #isReasoningModel}) are never picked automatically — they are slow and spend hidden
 *       reasoning tokens on what are short mechanical calls; name one explicitly to use it anyway.
 *       The first config whose key resolves wins.</li>
 * </ul>
 * Built through the shared {@link ChatModelFactory}, so every call is an ordinary traced LLM span.
 */
@Service
public class UtilityChatModelService {

    private static final Logger log = LoggerFactory.getLogger(UtilityChatModelService.class);
    private static final ModelCapabilityService CAPABILITIES = new ModelCapabilityService();

    /**
     * Name heuristic for models the registry doesn't know (self-hosted / gateway ids): reasoning
     * families and the usual "thinking" markers, as whole name segments. Keep in sync with
     * {@code UtilityChatModelServiceTest.reasoningHeuristic}.
     */
    static final Pattern REASONING_NAME = Pattern.compile(
            "(^|[/:._-])(o[1-9](-mini|-pro|-preview)?|r1|qwq|qvq|reasoner|reasoning|thinking|think|magistral|"
                    + "deepseek-r1|phi-4-reasoning|gpt-5(?!-chat)[a-z0-9.-]*)([/:._-]|$)",
            Pattern.CASE_INSENSITIVE);

    /** A built model plus which config it came from. */
    public record ResolvedChatModel(UUID modelConfigId, String modelName, ChatModel model) {
    }

    /**
     * {@code configured}: the project's explicit utility model (null = automatic);
     * {@code effective*}: what helper calls use right now in the project's default environment
     * (null when no chat model is usable).
     */
    public record UtilityModelView(UUID configuredModelConfigId, UUID effectiveModelConfigId, String effectiveModelName,
                                   boolean automatic) {
    }

    private final ModelConfigRepository modelConfigRepository;
    private final EnvironmentRepository environmentRepository;
    private final ModelCredentialResolver credentialResolver;
    private final ChatModelFactory chatModelFactory;
    private final ModelConfigMapper modelConfigMapper;
    private final ProjectRepository projectRepository;
    private final AuditService auditService;

    public UtilityChatModelService(ModelConfigRepository modelConfigRepository, EnvironmentRepository environmentRepository,
                                   ModelCredentialResolver credentialResolver, ChatModelFactory chatModelFactory,
                                   ModelConfigMapper modelConfigMapper, ProjectRepository projectRepository,
                                   AuditService auditService) {
        this.modelConfigRepository = modelConfigRepository;
        this.environmentRepository = environmentRepository;
        this.credentialResolver = credentialResolver;
        this.chatModelFactory = chatModelFactory;
        this.modelConfigMapper = modelConfigMapper;
        this.projectRepository = projectRepository;
        this.auditService = auditService;
    }

    /** True when {@code modelConfigId} is a chat-capable config usable in {@code projectId}. */
    public boolean isProjectChatModel(UUID modelConfigId, UUID projectId) {
        return modelConfigRepository.findById(modelConfigId)
                .filter(mc -> mc.getProjectId() == null || mc.getProjectId().equals(projectId))
                .filter(ModelConfigQueryService::isChatCapable)
                .isPresent();
    }

    public Optional<ResolvedChatModel> chatModel(UUID modelConfigId, UUID environmentId) {
        if (modelConfigId == null) {
            return Optional.empty();
        }
        UUID projectId = projectOf(environmentId);
        return modelConfigRepository.findById(modelConfigId)
                .filter(mc -> mc.getProjectId() == null || mc.getProjectId().equals(projectId))
                .filter(ModelConfigQueryService::isChatCapable)
                .flatMap(mc -> build(mc, environmentId));
    }

    /** The project's utility model in {@code environmentId}: explicit setting, else cheapest non-reasoning. */
    public Optional<ResolvedChatModel> utilityChatModel(UUID environmentId) {
        UUID projectId = projectOf(environmentId);
        if (projectId == null) {
            return Optional.empty();
        }
        UUID configured = configuredUtilityModel(projectId);
        if (configured != null) {
            Optional<ResolvedChatModel> explicit = chatModel(configured, environmentId);
            if (explicit.isPresent()) {
                return explicit;
            }
            log.debug("Project {} utility model {} isn't usable in environment {}; using the automatic choice",
                    projectId, configured, environmentId);
        }
        return cheapestChatModel(environmentId);
    }

    /** The automatic choice only: the cheapest usable non-reasoning chat model of the project. */
    public Optional<ResolvedChatModel> cheapestChatModel(UUID environmentId) {
        UUID projectId = projectOf(environmentId);
        if (projectId == null) {
            return Optional.empty();
        }
        for (ModelConfigEntity mc : rankByCost(modelConfigRepository.findByProjectId(projectId).stream()
                .filter(ModelConfigQueryService::isChatCapable).toList())) {
            Optional<ResolvedChatModel> built = build(mc, environmentId);
            if (built.isPresent()) {
                return built;
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ project setting

    public UtilityModelView view(UUID projectId) {
        ProjectEntity project = projectRepository.findById(projectId).orElseThrow(() -> new NoSuchElementException("Project not found"));
        UUID env = environmentRepository.findByProjectId(projectId).stream().findFirst().map(EnvironmentEntity::getId).orElse(null);
        Optional<ResolvedChatModel> effective = env == null ? Optional.empty() : utilityChatModel(env);
        UUID configured = project.getUtilityModelConfigId();
        return new UtilityModelView(configured, effective.map(ResolvedChatModel::modelConfigId).orElse(null),
                effective.map(ResolvedChatModel::modelName).orElse(null),
                configured == null || effective.map(e -> !e.modelConfigId().equals(configured)).orElse(true));
    }

    /** Sets (or, with null, clears) the project's explicit utility model. Must be a chat model of the project. */
    @Transactional
    public UtilityModelView set(UUID projectId, UUID modelConfigId, String actorPrincipal) {
        ProjectEntity project = projectRepository.findById(projectId).orElseThrow(() -> new NoSuchElementException("Project not found"));
        if (modelConfigId != null && !isProjectChatModel(modelConfigId, projectId)) {
            throw new InvalidFieldException("modelConfigId",
                    "modelConfigId must be a chat model of this project");
        }
        UUID before = project.getUtilityModelConfigId();
        project.setUtilityModelConfigId(modelConfigId);
        projectRepository.save(project);
        if (auditService != null) {
            auditService.record(ActorType.USER, actorPrincipal, "UPDATE", "ProjectUtilityModel", projectId,
                    JsonNodeFactory.instance.objectNode().put("modelConfigId", before == null ? null : before.toString()),
                    JsonNodeFactory.instance.objectNode().put("modelConfigId", modelConfigId == null ? null : modelConfigId.toString()),
                    null, null, project.getOrganizationId(), projectId, null);
        }
        return view(projectId);
    }

    private UUID configuredUtilityModel(UUID projectId) {
        return projectRepository == null ? null
                : projectRepository.findById(projectId).map(ProjectEntity::getUtilityModelConfigId).orElse(null);
    }

    // ------------------------------------------------------------------ ranking

    /** Non-reasoning chat models, cheapest first (see class javadoc). Pure, for tests. */
    static List<ModelConfigEntity> rankByCost(List<ModelConfigEntity> configs) {
        return configs.stream()
                .filter(mc -> !isReasoningModel(mc))
                .sorted(Comparator.comparingDouble(UtilityChatModelService::price)
                        .thenComparing(mc -> mc.getModelName() == null ? "" : mc.getModelName()))
                .toList();
    }

    /**
     * Whether a model config is a reasoning model: the stored {@code kind} says {@code REASONING}; else
     * the model registry, when it knows the id; else the {@link #REASONING_NAME} heuristic.
     */
    public static boolean isReasoningModel(ModelConfigEntity mc) {
        if (mc.getKind() != null && ModelCapabilityService.ModelKind.REASONING.name().equalsIgnoreCase(mc.getKind().trim())) {
            return true;
        }
        ModelCapabilityService.ModelInfo info = CAPABILITIES.describe(mc.getProvider(), mc.getModelName());
        if (info.known()) {
            return info.kind() == ModelCapabilityService.ModelKind.REASONING;
        }
        return isReasoningName(mc.getModelName());
    }

    static boolean isReasoningName(String modelName) {
        return modelName != null && REASONING_NAME.matcher(modelName.toLowerCase(Locale.ROOT)).find();
    }

    static double price(ModelConfigEntity mc) {
        ModelCapabilityService.ModelInfo info = CAPABILITIES.describe(mc.getProvider(), mc.getModelName());
        if (info.inputUsdPerMillion() == null) {
            return Double.MAX_VALUE;
        }
        return info.inputUsdPerMillion() + (info.outputUsdPerMillion() == null ? 0 : info.outputUsdPerMillion());
    }

    private Optional<ResolvedChatModel> build(ModelConfigEntity mc, UUID environmentId) {
        try {
            String key = credentialResolver.resolveApiKey(mc, environmentId);
            ChatModel model = chatModelFactory.createChatModel(modelConfigMapper.toDomain(mc), key);
            return Optional.of(new ResolvedChatModel(mc.getId(), mc.getModelName(), model));
        } catch (RuntimeException e) {
            log.debug("Model config {} is not usable in environment {}: {}", mc.getId(), environmentId, e.toString());
            return Optional.empty();
        }
    }

    private UUID projectOf(UUID environmentId) {
        return environmentId == null ? null : environmentRepository.findById(environmentId).map(EnvironmentEntity::getProjectId).orElse(null);
    }
}
