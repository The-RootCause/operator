package com.platform.application.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.audit.AuditService;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRequiredException;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.function.engine.FunctionEngine;
import com.platform.application.function.engine.FunctionExpressionException;
import com.platform.application.function.engine.FunctionRunInput;
import com.platform.application.function.engine.FunctionRunOutcome;
import com.platform.application.function.engine.FunctionValidationContext;
import com.platform.application.function.engine.FunctionValidationError;
import com.platform.application.function.engine.FunctionValidator;
import com.platform.application.gitwrite.ChangeProposalResult;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.lifecycle.TranscriptLifecycleEvent;
import com.platform.application.modelconfig.ModelConfigQueryService;
import com.platform.application.runtime.RuntimeApiException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.ActorType;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.FunctionEntity;
import com.platform.persistence.jpa.entity.FunctionRunEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.FunctionRepository;
import com.platform.persistence.jpa.repository.FunctionRunRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Functions use cases (docs/functions.md): the git-backed definition resource (list/get/validate/
 * test/create/change/delete), manual and runtime runs, run history and the lifecycle trigger
 * dispatch. Create/change follow the test-first rule: a passing {@code testRunId} from
 * {@link #test} over the same normalized definition (hash: environment + definition), else 409
 * {@code test_required}.
 */
@Service
public class FunctionService {

    private static final Logger log = LoggerFactory.getLogger(FunctionService.class);
    public static final String TRIGGER_MANUAL = "manual";
    private static final Set<String> TEST_TRIGGERS = Set.of(TRIGGER_MANUAL, TranscriptLifecycleEvent.TRANSCRIPT_ENDED,
            TranscriptLifecycleEvent.TRANSCRIPT_TIMEOUT, TranscriptLifecycleEvent.HANDOFF_ENDED,
            FunctionHookService.CONVERSATION_STARTED, FunctionHookService.TURN_STARTED);
    private static final int MAX_PAGE = 200;

    private final FunctionRepository functionRepository;
    private final FunctionRunRepository runRepository;
    private final EnvironmentRepository environmentRepository;
    private final ProjectRepository projectRepository;
    private final ConversationRepository conversationRepository;
    private final GitChangeProposalService gitChangeProposalService;
    private final FunctionValidator validator;
    private final FunctionEngine engine;
    private final FunctionRunner runner;
    private final FunctionPortAdapters adapters;
    private final TestRunRegistry testRunRegistry;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final FunctionsConfig.FunctionSettings settings;

    public FunctionService(FunctionRepository functionRepository, FunctionRunRepository runRepository,
                           EnvironmentRepository environmentRepository, ProjectRepository projectRepository,
                           ConversationRepository conversationRepository, GitChangeProposalService gitChangeProposalService,
                           FunctionValidator validator, FunctionEngine engine, FunctionRunner runner,
                           FunctionPortAdapters adapters, TestRunRegistry testRunRegistry, AuditService auditService,
                           ObjectMapper objectMapper, FunctionsConfig.FunctionSettings settings) {
        this.functionRepository = functionRepository;
        this.runRepository = runRepository;
        this.environmentRepository = environmentRepository;
        this.projectRepository = projectRepository;
        this.conversationRepository = conversationRepository;
        this.gitChangeProposalService = gitChangeProposalService;
        this.validator = validator;
        this.engine = engine;
        this.runner = runner;
        this.adapters = adapters;
        this.testRunRegistry = testRunRegistry;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.settings = settings;
    }

    // ============================================================================ definitions

    public List<FunctionViews.FunctionSummary> list(UUID environmentId) {
        requireEnvironment(environmentId);
        List<FunctionEntity> functions = functionRepository.findByEnvironmentId(environmentId);
        Map<UUID, FunctionRunEntity> latest = new HashMap<>();
        if (!functions.isEmpty()) {
            runRepository.findLatestForFunctions(functions.stream().map(FunctionEntity::getId).toList())
                    .forEach(r -> latest.put(r.getFunctionId(), r));
        }
        return functions.stream()
                .sorted(Comparator.comparing(FunctionEntity::getSlug))
                .map(f -> toSummary(f, latest.get(f.getId())))
                .toList();
    }

    public FunctionViews.FunctionDto get(UUID environmentId, UUID functionId) {
        FunctionEntity f = requireFunction(environmentId, functionId);
        FunctionRunEntity last = runRepository.findFirstByFunctionIdOrderByStartedAtDesc(f.getId()).orElse(null);
        FunctionViews.FunctionSummary s = toSummary(f, last);
        return new FunctionViews.FunctionDto(s.id(), s.environmentId(), s.slug(), s.name(), s.description(), s.triggers(),
                s.stepCount(), s.syncStatus(), s.updatedAt(), s.lastRun(), f.getFilePath(), f.getDefinition(),
                f.getSourceCommitSha(), f.getSourceBlobSha());
    }

    public FunctionViews.ValidationResult validate(UUID environmentId, JsonNode definition) {
        requireEnvironment(environmentId);
        List<FunctionViews.ValidationError> errors = validationErrors(environmentId, normalize(definition, null));
        return new FunctionViews.ValidationResult(errors.isEmpty(), errors);
    }

    public record TestRequest(JsonNode definition, UUID transcriptId, JsonNode params, String trigger, boolean sideEffects) {
    }

    /** Runs a draft definition (never persisted). Side-effect steps are DRY unless {@code sideEffects}. */
    public FunctionViews.FunctionRunDto test(UUID environmentId, TestRequest request, String actorId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        JsonNode definition = normalize(request.definition(), null);
        requireValid(environmentId, definition);
        String trigger = request.trigger() == null || request.trigger().isBlank() ? TRIGGER_MANUAL : request.trigger();
        if (!TEST_TRIGGERS.contains(trigger)) {
            throw new InvalidFieldException("trigger", "trigger must be one of " + String.join(", ", TEST_TRIGGERS));
        }
        ConversationEntity conversation = request.transcriptId() == null ? null
                : requireConversationInEnvironment(request.transcriptId(), environmentId);
        validatedParams(definition, request.params());
        String slug = FunctionDefinitions.text(definition, "slug");
        Instant started = Instant.now();
        FunctionRunOutcome outcome = runner.executeTest(slug, definition, environmentId, conversation, request.params(),
                trigger, request.sideEffects(), actorId == null ? "function-test" : actorId);
        Instant finished = Instant.now();
        String testRunId = testRunRegistry.record(environment.getProjectId(), ConnectionType.FUNCTION,
                definitionHash(environmentId, definition), outcome.succeeded(), Set.of());
        return new FunctionViews.FunctionRunDto(null, null, slug, conversation == null ? null : conversation.getId(),
                trigger, outcome.succeeded() ? "SUCCEEDED" : "FAILED", outcome.error(), started, finished,
                Duration.between(started, finished).toMillis(), environmentId,
                outcome.params() == null ? objectMapper.createObjectNode() : outcome.params(), outcome.output(),
                objectMapper.valueToTree(outcome.steps()), null, actorId, testRunId);
    }

    public GitChangeProposalService.NewEntityResult create(UUID environmentId, JsonNode rawDefinition, String testRunId,
                                                          String actorId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        JsonNode definition = normalize(rawDefinition, null);
        requireValid(environmentId, definition);
        requirePassingTest(environment, testRunId, definition);
        return gitChangeProposalService.proposeNewFunction(environmentId, definition, actorId);
    }

    public ChangeProposalResult change(UUID environmentId, UUID functionId, JsonNode rawDefinition, String baseCommitSha,
                                       String testRunId, String actorId) {
        EnvironmentEntity environment = requireEnvironment(environmentId);
        FunctionEntity existing = requireFunction(environmentId, functionId);
        JsonNode definition = normalize(rawDefinition, existing.getSlug());
        requireValid(environmentId, definition);
        requirePassingTest(environment, testRunId, definition);
        return gitChangeProposalService.proposeFunctionChange(environmentId, functionId, definition, baseCommitSha, actorId);
    }

    public ChangeProposalResult delete(UUID environmentId, UUID functionId, String actorId) {
        requireFunction(environmentId, functionId);
        return gitChangeProposalService.deleteFunction(environmentId, functionId, actorId);
    }

    // =================================================================================== runs

    /** Manual run from the management API (MEMBER). */
    public FunctionViews.FunctionRunDto runManual(UUID environmentId, UUID functionId, UUID transcriptId, JsonNode params,
                                                  boolean wait, String actorId) {
        FunctionEntity function = requireFunction(environmentId, functionId);
        return startManual(function, transcriptId, params, wait, ActorType.USER, actorId);
    }

    /**
     * Manual run from the runtime API ({@code POST /state/transcript/{transcriptId}/functions/{slug}/run}):
     * the transcript's environment must belong to the key's project; anything else is the same 404.
     */
    public FunctionViews.FunctionRunDto runForTranscript(UUID projectId, String keyPrefix, String transcriptId, String slug,
                                                         JsonNode params, boolean wait) {
        UUID conversationId;
        try {
            conversationId = UUID.fromString(transcriptId);
        } catch (IllegalArgumentException e) {
            throw new NoSuchElementException("Transcript not found: " + transcriptId);
        }
        ConversationEntity conversation = conversationRepository.findById(conversationId)
                .filter(c -> environmentRepository.findById(c.getEnvironmentId())
                        .map(env -> env.getProjectId().equals(projectId)).orElse(false))
                .orElseThrow(() -> new NoSuchElementException("Transcript not found: " + transcriptId));
        FunctionEntity function = functionRepository.findByEnvironmentIdAndSlug(conversation.getEnvironmentId(), slug)
                .orElseThrow(() -> new NoSuchElementException("Function not found: " + slug));
        return startManual(function, conversation.getId(), params, wait, ActorType.SYSTEM, "runtime:" + keyPrefix);
    }

    private FunctionViews.FunctionRunDto startManual(FunctionEntity function, UUID transcriptId, JsonNode params,
                                                     boolean wait, ActorType actorType, String actorId) {
        if (transcriptId != null) {
            requireConversationInEnvironment(transcriptId, function.getEnvironmentId());
        }
        JsonNode validated = validatedParams(function.getDefinition(), params);
        FunctionRunEntity row = runRepository.save(FunctionRunEntity.builder()
                .functionId(function.getId())
                .functionSlug(function.getSlug())
                .environmentId(function.getEnvironmentId())
                .conversationId(transcriptId)
                .sourceCommitSha(function.getSourceCommitSha())
                .trigger(TRIGGER_MANUAL)
                .params(validated)
                .status("RUNNING")
                .steps(objectMapper.createArrayNode())
                .startedAt(Instant.now())
                .triggeredBy(actorId)
                .build());
        audit(actorType, actorId, "function.run", function, Map.of("runId", row.getId().toString(),
                "transcriptId", String.valueOf(transcriptId)));
        Future<?> future;
        try {
            future = runner.submit(new FunctionRunner.PersistedRun(row.getId(), function.getId(), function.getSlug(),
                    function.getDefinition(), function.getSourceCommitSha(), function.getEnvironmentId(), transcriptId,
                    params, TRIGGER_MANUAL, null, actorId));
        } catch (RejectedExecutionException e) {
            throw new RuntimeApiException(429, "functions_busy",
                    "Too many function runs are queued; try again shortly.");
        }
        if (wait) {
            try {
                future.get(settings.waitTimeout().toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Still running: the caller gets the RUNNING row and polls GET /function-runs/{id}.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | CancellationException e) {
                log.debug("Function run {} ended abnormally", row.getId(), e);
            }
        }
        return toDto(runRepository.findById(row.getId()).orElse(row));
    }

    public List<FunctionViews.FunctionRunSummary> listRuns(UUID environmentId, UUID functionId, Integer limit, Instant before) {
        FunctionEntity function = requireFunction(environmentId, functionId);
        PageRequest page = PageRequest.of(0, pageSize(limit));
        List<FunctionRunEntity> rows = before == null
                ? runRepository.findByFunctionIdOrderByStartedAtDesc(function.getId(), page)
                : runRepository.findByFunctionIdAndStartedAtBeforeOrderByStartedAtDesc(function.getId(), before, page);
        return rows.stream().map(FunctionService::toRunSummary).toList();
    }

    public FunctionViews.FunctionRunDto getRun(UUID runId) {
        return runRepository.findById(runId).map(this::toDto)
                .orElseThrow(() -> new NoSuchElementException("Function run not found: " + runId));
    }

    public List<FunctionViews.FunctionRunSummary> listConversationRuns(UUID conversationId, Integer limit) {
        if (conversationRepository.findById(conversationId).isEmpty()) {
            throw new NoSuchElementException("Conversation not found: " + conversationId);
        }
        return runRepository.findByConversationIdOrderByStartedAtDesc(conversationId, PageRequest.of(0, pageSize(limit)))
                .stream().map(FunctionService::toRunSummary).toList();
    }

    // ============================================================================== lifecycle

    /**
     * Lifecycle dispatch (called by {@link FunctionLifecycleListener} on the worker pool): every
     * function of the conversation's environment with a matching trigger gets one idempotent run
     * row per (function, conversation, trigger) — SKIPPED when its {@code when} guard is false,
     * otherwise RUNNING and executed. Never throws.
     */
    public void dispatchLifecycle(TranscriptLifecycleEvent event) {
        List<FunctionEntity> candidates;
        ConversationEntity conversation;
        try {
            conversation = conversationRepository.findById(event.conversationId()).orElse(null);
            if (conversation == null) {
                return;
            }
            UUID environmentId = event.environmentId() != null ? event.environmentId() : conversation.getEnvironmentId();
            candidates = functionRepository.findByEnvironmentId(environmentId).stream()
                    .filter(f -> f.getTriggerTypes() != null && containsText(f.getTriggerTypes(), event.type()))
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Function lifecycle dispatch for conversation {} failed", event.conversationId(), e);
            return;
        }
        if (candidates.isEmpty()) {
            return;
        }
        JsonNode transcript = runner.transcriptOf(conversation);
        JsonNode state = runner.stateOf(conversation.getId());
        for (FunctionEntity function : candidates) {
            try {
                dispatchOne(function, conversation, transcript, state, event);
            } catch (RuntimeException e) {
                log.warn("Function {} lifecycle run for conversation {} failed to start", function.getSlug(),
                        conversation.getId(), e);
            }
        }
    }

    private void dispatchOne(FunctionEntity function, ConversationEntity conversation, JsonNode transcript, JsonNode state,
                             TranscriptLifecycleEvent event) {
        String triggeredBy = "system:" + event.type();
        JsonNode validatedParams;
        String failure = null;
        boolean skip = false;
        try {
            validatedParams = engine.applyParams(function.getDefinition(), null);
        } catch (IllegalArgumentException e) {
            validatedParams = objectMapper.createObjectNode();
            failure = e.getMessage();
        }
        if (failure == null) {
            String when = guardOf(function.getDefinition(), event.type());
            if (when != null && !when.isBlank()) {
                try {
                    JsonNode context = engine.buildContext(new FunctionRunInput(
                            function.getDefinition(), function.getEnvironmentId(), conversation.getId(), transcript, state,
                            null, event.type(), event.reason(), false, false, triggeredBy,
                            runner.systemFor(conversation.getId(), function.getEnvironmentId())), validatedParams);
                    skip = !engine.evaluateTriggerGuard(when, context);
                } catch (RuntimeException e) {
                    failure = "trigger guard failed: " + (e instanceof IllegalArgumentException
                            || e instanceof FunctionExpressionException
                            ? e.getMessage() : e.getClass().getSimpleName());
                }
            }
        }
        UUID runId = UUID.randomUUID();
        Instant now = Instant.now();
        String status = failure != null ? "FAILED" : skip ? "SKIPPED" : "RUNNING";
        int claimed = runRepository.insertLifecycleRun(runId, function.getId(), function.getSlug(), function.getEnvironmentId(),
                conversation.getId(), function.getSourceCommitSha(), event.type(), event.reason(),
                validatedParams.toString(), status, failure, now, "RUNNING".equals(status) ? null : now, triggeredBy);
        if (claimed == 0) {
            return; // idempotent: this (function, conversation, trigger) already ran
        }
        if (!"RUNNING".equals(status)) {
            runRepository.findById(runId).ifPresent(runner::publishCompleted);
            return;
        }
        try {
            runner.submit(new FunctionRunner.PersistedRun(runId, function.getId(), function.getSlug(), function.getDefinition(),
                    function.getSourceCommitSha(), function.getEnvironmentId(), conversation.getId(), null, event.type(),
                    event.reason(), triggeredBy));
        } catch (RejectedExecutionException e) {
            log.warn("Function {} lifecycle run {} rejected: worker pool full", function.getSlug(), runId);
        }
    }

    private static String guardOf(JsonNode definition, String type) {
        JsonNode triggers = definition == null ? null : definition.get("triggers");
        if (triggers == null || !triggers.isArray()) {
            return null;
        }
        for (JsonNode t : triggers) {
            if (type.equals(t.path("on").asText(null))) {
                JsonNode when = t.get("when");
                return when == null || when.isNull() ? null : when.asText();
            }
        }
        return null;
    }

    private static boolean containsText(JsonNode array, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.asText())) {
                return true;
            }
        }
        return false;
    }

    // ================================================================================ helpers

    /** Drops {@code id}, forces {@code slug} when given (change), keeps everything else. */
    private JsonNode normalize(JsonNode definition, String forcedSlug) {
        if (definition == null || !definition.isObject()) {
            throw new InvalidFieldException("definition", "definition must be a JSON object");
        }
        ObjectNode copy = ((ObjectNode) definition).deepCopy();
        copy.remove("id");
        if (forcedSlug != null && (!copy.hasNonNull("slug") || copy.get("slug").asText().isBlank())) {
            copy.put("slug", forcedSlug);
        }
        return copy;
    }

    private List<FunctionViews.ValidationError> validationErrors(UUID environmentId, JsonNode definition) {
        FunctionValidationContext ctx = new FunctionValidationContext() {
            @Override
            public boolean modelConfigExists(String modelConfigRef) {
                return adapters.usableModelConfig(environmentId, modelConfigRef).isPresent();
            }

            @Override
            public ModelRef modelConfig(String modelConfigRef) {
                return adapters.modelConfig(environmentId, modelConfigRef)
                        .map(mc -> ModelConfigQueryService.isChatCapable(mc) ? ModelRef.CHAT_MODEL : ModelRef.NOT_A_CHAT_MODEL)
                        .orElse(ModelRef.NOT_FOUND);
            }

            @Override
            public boolean toolExists(String toolSlug) {
                return adapters.callableTool(environmentId, toolSlug).isPresent();
            }
        };
        List<FunctionViews.ValidationError> out = new ArrayList<>();
        for (FunctionValidationError e : validator.validate(definition, ctx)) {
            out.add(new FunctionViews.ValidationError(e.path(), e.message()));
        }
        return out;
    }

    private void requireValid(UUID environmentId, JsonNode definition) {
        List<FunctionViews.ValidationError> errors = validationErrors(environmentId, definition);
        if (!errors.isEmpty()) {
            throw new FunctionDefinitionInvalidException(errors);
        }
    }

    private JsonNode validatedParams(JsonNode definition, JsonNode params) {
        if (params != null && !params.isNull() && !params.isObject()) {
            throw new InvalidFieldException("params", "params must be a JSON object");
        }
        try {
            return engine.applyParams(definition, params);
        } catch (InvalidFieldException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new InvalidFieldException("params", e.getMessage());
        }
    }

    /** 409 {@code test_required} unless {@code testRunId} is a SUCCEEDED test of exactly this definition. */
    private void requirePassingTest(EnvironmentEntity environment, String testRunId, JsonNode definition) {
        try {
            testRunRegistry.requirePassing(environment.getProjectId(), ConnectionType.FUNCTION, testRunId,
                    definitionHash(environment.getId(), definition));
        } catch (TestRequiredException e) {
            String message = testRunId == null || testRunId.isBlank()
                    ? "Test the function (POST .../functions/test) before saving"
                    : e.getMessage().replace("connection", "function").replace("settings", "definition")
                            .replace("fix the failing checks", "fix the failing steps");
            throw new TestRequiredException(message);
        }
    }

    private String definitionHash(UUID environmentId, JsonNode definition) {
        return testRunRegistry.hash(Map.of("environmentId", environmentId.toString(), "definition", definition), List.of());
    }

    private static int pageSize(Integer limit) {
        return limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_PAGE);
    }

    private EnvironmentEntity requireEnvironment(UUID environmentId) {
        return environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
    }

    private FunctionEntity requireFunction(UUID environmentId, UUID functionId) {
        return functionRepository.findById(functionId)
                .filter(f -> f.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Function not found: " + functionId));
    }

    private ConversationEntity requireConversationInEnvironment(UUID conversationId, UUID environmentId) {
        return conversationRepository.findById(conversationId)
                .filter(c -> c.getEnvironmentId().equals(environmentId))
                .orElseThrow(() -> new NoSuchElementException("Transcript not found in this environment: " + conversationId));
    }

    private void audit(ActorType actorType, String actorId, String action, FunctionEntity function, Map<String, String> after) {
        EnvironmentEntity environment = environmentRepository.findById(function.getEnvironmentId()).orElse(null);
        ProjectEntity project = environment == null ? null : projectRepository.findById(environment.getProjectId()).orElse(null);
        if (project == null) {
            return; // audit_log.organization_id is NOT NULL
        }
        auditService.record(actorType, actorId, action, "function", function.getId(), null,
                objectMapper.valueToTree(after), null, null, project.getOrganizationId(), project.getId(), environment.getId());
    }

    private FunctionViews.FunctionSummary toSummary(FunctionEntity f, FunctionRunEntity last) {
        var domain = FunctionDefinitions.toDomain(f);
        JsonNode steps = f.getDefinition() == null ? null : f.getDefinition().get("steps");
        return new FunctionViews.FunctionSummary(f.getId(), f.getEnvironmentId(), f.getSlug(), f.getName(),
                f.getDescription(), domain.triggerTypes(), steps != null && steps.isArray() ? steps.size() : 0,
                f.getSyncStatus() == null ? null : f.getSyncStatus().name(), f.getUpdatedAt(),
                last == null ? null : new FunctionViews.LastRun(last.getId(), last.getStatus(), last.getStartedAt()));
    }

    private static Long duration(FunctionRunEntity r) {
        return r.getStartedAt() == null || r.getFinishedAt() == null ? null
                : Duration.between(r.getStartedAt(), r.getFinishedAt()).toMillis();
    }

    static FunctionViews.FunctionRunSummary toRunSummary(FunctionRunEntity r) {
        return new FunctionViews.FunctionRunSummary(r.getId(), r.getFunctionId(), r.getFunctionSlug(), r.getConversationId(),
                r.getTrigger(), r.getStatus(), r.getError(), r.getStartedAt(), r.getFinishedAt(), duration(r));
    }

    FunctionViews.FunctionRunDto toDto(FunctionRunEntity r) {
        return new FunctionViews.FunctionRunDto(r.getId(), r.getFunctionId(), r.getFunctionSlug(), r.getConversationId(),
                r.getTrigger(), r.getStatus(), r.getError(), r.getStartedAt(), r.getFinishedAt(), duration(r),
                r.getEnvironmentId(), r.getParams() == null ? objectMapper.createObjectNode() : r.getParams(), r.getOutput(),
                r.getSteps() == null ? objectMapper.createArrayNode() : r.getSteps(), r.getSourceCommitSha(),
                r.getTriggeredBy(), null);
    }
}
