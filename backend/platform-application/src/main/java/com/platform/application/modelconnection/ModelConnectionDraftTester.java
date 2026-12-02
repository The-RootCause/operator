package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.chat.ChatExecutionService;
import com.platform.application.chat.ModelFallbackRetryExecutor;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelCapabilityService.ModelInfo;
import com.platform.application.modelconfig.ModelCapabilityService.ModelKind;
import com.platform.application.modelconnection.ModelConnectionDtos.Check;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionPayload;
import com.platform.application.modelconnection.ModelConnectionDtos.DraftTestRequest;
import com.platform.application.modelconnection.ModelConnectionDtos.DraftTestResult;
import com.platform.application.modelconnection.ModelConnectionDtos.ModelSelection;
import com.platform.application.modelconnection.ModelConnectionDtos.Reply;
import com.platform.application.modelconnection.ModelConnectionDtos.ToolCallView;
import com.platform.application.modelconnection.ModelConnectionDiscovery.ResolvedCredential;
import com.platform.domain.ModelConfig;
import com.platform.domain.Provider;
import com.platform.domain.Tool;
import com.platform.langchain4j.assembly.AgentAssembler;
import com.platform.langchain4j.assembly.AssemblyRequest;
import com.platform.langchain4j.assembly.Assistant;
import com.platform.langchain4j.assembly.ChatCallbacks;
import com.platform.langchain4j.assembly.ChatModelFactory;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.discovery.ModelDiscoveryClient;
import com.platform.langchain4j.discovery.ModelDiscoveryClient.DiscoveryResult;
import com.platform.langchain4j.variables.ToolParamBindingResolver;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ModelConfigEntity;
import com.platform.persistence.jpa.entity.ModelConnectionEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Draft test for language-model connections ({@code POST /api/v1/projects/{projectId}/model-connections/test},
 * contract v2 §1): "Try it before you save".
 *
 * <p><b>Replies.</b> The prompt runs through every enabled non-embedding model <em>as</em> the
 * given agent ({@code asAgentId}), using its real instructions, granted tools, KB retrievers and
 * delegatable subagents. Assembly goes through {@code ChatExecutionService.buildDraftAssemblyRequest}
 * and {@code AgentAssembler}, the same path a real chat turn uses. Nothing is persisted: no
 * conversation, messages, traces or audit rows. Without {@code asAgentId}, the agent defaults to the
 * environment's main agent. If there's none, the model gets the bare prompt with no instructions
 * and no tools.
 *
 * <p><b>Tool calls really execute</b> ({@code toolExecution: "LIVE"} in the response). That's the
 * same choice as the chat console and {@code POST /api/v1/tools/test-run}, and it's the only way the
 * reply shows what the agent would really say ("it shipped yesterday with DHL"). Each call is
 * reported as {@code name} + {@code argsPreview} ({@code order_id: "4821"}) + whether the arguments
 * were valid JSON covering the schema's required properties. The fallback check sends a fixed
 * "Reply with the single word: ok" so it never triggers tools a second time.
 *
 * <p><b>Checks</b> (omitted when they don't apply):
 * <ul>
 *   <li><b>KEY_ACCESS</b>: the provider's list-models call accepts the key, and each chosen model
 *       is in the listing. Skipped when the listing is empty, as with Azure resources that don't
 *       list deployments.</li>
 *   <li><b>STREAMING</b>: every reply streamed at least one token; the detail is the default
 *       model's time to first token.</li>
 *   <li><b>TOOL_CALLS</b>: only when the models made tool calls; "valid of total".</li>
 *   <li><b>EMBEDDING_DIMS</b>: one per enabled embedding model. A real embed call; the vector
 *       length is compared against the registry and against every KB in the project whose index
 *       was built with that same model.</li>
 *   <li><b>FALLBACK</b>: only when a fallback is set. The real {@link ModelFallbackRetryExecutor}
 *       runs with the primary marked as timed out ({@code chatSimulatingPrimaryFailure}), so the
 *       fallback's own key resolution and assembly are exercised. The detail is "simulated".</li>
 * </ul>
 *
 * <p><b>Cost</b>: input and output tokens times the registry's approximate list prices.
 * {@code costIsApproximate} is always true.
 */
@Service
public class ModelConnectionDraftTester {

    private static final Logger log = LoggerFactory.getLogger(ModelConnectionDraftTester.class);
    static final String FALLBACK_PROMPT = "Reply with the single word: ok";
    static final int DEFAULT_TIMEOUT_SECONDS = 60;
    /**
     * Wall-clock budget of one draft test request. The browser reaches the backend through the
     * Next.js rewrite proxy (frontend-next {@code next.config.ts}, {@code experimental.proxyTimeout});
     * staying well under its limit means the wizard always gets a real result, with slow checks
     * marked "timed out", instead of a proxy 500.
     */
    static final int TEST_BUDGET_SECONDS = 25;
    /** Longest any one check (reply, embedding probe, fallback) may take, even with a larger timeout limit. */
    static final int MAX_CHECK_SECONDS = 20;
    /** Least time the checks get after a slow KEY_ACCESS. */
    static final int MIN_CHECK_SECONDS = 5;
    private static final int MAX_TEXT = 4_000;
    private static final int MAX_ARGS_PREVIEW = 200;

    private final ModelConnectionService connections;
    private final ModelConnectionValidator validator;
    private final ModelConnectionDiscovery discovery;
    private final ModelConnectionMaterializer materializer;
    private final ChatExecutionService chatExecutionService;
    private final AgentAssembler agentAssembler;
    private final ModelFallbackRetryExecutor fallbackExecutor;
    private final ChatModelFactory chatModelFactory;
    private final EmbeddingModelFactory embeddingModelFactory;
    private final ModelDiscoveryClient discoveryClient;
    private final ModelCapabilityService capabilities;
    private final TestRunRegistry testRunRegistry;
    private final AgentRepository agentRepository;
    private final EnvironmentRepository environmentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final ModelConfigRepository modelConfigRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final ModelCredentialResolver credentialResolver;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** Runs the blocking provider calls (embedding probes, the agent-less fallback) so they can be bounded. */
    private final ExecutorService checkExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public ModelConnectionDraftTester(ModelConnectionService connections, ModelConnectionValidator validator,
                                      ModelConnectionDiscovery discovery, ModelConnectionMaterializer materializer,
                                      ChatExecutionService chatExecutionService,
                                      AgentAssembler agentAssembler, ModelFallbackRetryExecutor fallbackExecutor,
                                      ChatModelFactory chatModelFactory, EmbeddingModelFactory embeddingModelFactory,
                                      ModelDiscoveryClient discoveryClient, ModelCapabilityService capabilities,
                                      TestRunRegistry testRunRegistry, AgentRepository agentRepository,
                                      EnvironmentRepository environmentRepository,
                                      KnowledgeBaseRepository knowledgeBaseRepository,
                                      ModelConfigRepository modelConfigRepository,
                                      ModelConnectionRepository modelConnectionRepository,
                                      ModelCredentialResolver credentialResolver) {
        this.connections = connections;
        this.validator = validator;
        this.discovery = discovery;
        this.materializer = materializer;
        this.chatExecutionService = chatExecutionService;
        this.agentAssembler = agentAssembler;
        this.fallbackExecutor = fallbackExecutor;
        this.chatModelFactory = chatModelFactory;
        this.embeddingModelFactory = embeddingModelFactory;
        this.discoveryClient = discoveryClient;
        this.capabilities = capabilities;
        this.testRunRegistry = testRunRegistry;
        this.agentRepository = agentRepository;
        this.environmentRepository = environmentRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.credentialResolver = credentialResolver;
    }

    public DraftTestResult run(UUID projectId, DraftTestRequest request) {
        long startedNanos = System.nanoTime();
        ConnectionPayload payload = request.toPayload();
        String provider = validator.normalizeProvider(payload.provider());
        ModelConnectionEntity existing = null;
        if (request.connectionId() != null) {
            existing = connections.requireConnection(request.connectionId());
            if (!existing.getProjectId().equals(projectId)) {
                throw new NoSuchElementException("Model connection not found: " + request.connectionId());
            }
        }
        validator.validatePayload(projectId, provider, payload, existing);
        Provider configProvider = existing != null
                ? ModelConnectionSupport.configProviderOf(existing, connections.modelsOf(existing.getId()))
                : LanguageModelProviders.require(provider).configProvider();
        String prompt = request.prompt() == null || request.prompt().isBlank() ? "Hello! What can you help me with?" : request.prompt();

        AgentEntity agent = resolveAgent(projectId, request);
        UUID envId = request.environmentId() != null ? request.environmentId() : agent != null ? agent.getEnvironmentId() : null;
        ResolvedCredential credential = discovery.resolveCredential(projectId, payload.credentialRef(), payload.secretValue(),
                envId, request.connectionId());
        String envName = credential.environmentName();

        List<Check> checks = new ArrayList<>();
        List<Reply> replies = new ArrayList<>();
        double[] cost = {0.0};
        boolean[] anyPrice = {false};

        // ---- KEY_ACCESS -------------------------------------------------------------------------
        List<ModelSelection> enabled = ModelConnectionSupport.enabledModels(payload);
        Check keyAccess = keyAccessCheck(projectId, provider, payload, credential, enabled, request.connectionId());
        checks.add(keyAccess);

        if (keyAccess.ok()) {
            List<ModelSelection> chatModels = enabled.stream()
                    .filter(m -> validator.kindOf(configProvider, m) != ModelKind.EMBEDDING).toList();
            ModelSelection defaultChat = chatModels.stream()
                    .filter(m -> ModelConnectionService.ROLE_DEFAULT_CHAT.equals(m.role())).findFirst()
                    .orElse(chatModels.isEmpty() ? null : chatModels.get(0));
            // The reply is tagged "default" only when that model will really hold the project's
            // DEFAULT_CHAT role; otherwise the first chat model is just the one the fallback is tried
            // behind.
            ModelSelection taggedDefault = defaultChat != null
                    && ModelConnectionService.ROLE_DEFAULT_CHAT.equals(defaultChat.role()) ? defaultChat : null;
            int timeoutSeconds = payload.limits() != null && payload.limits().timeoutSeconds() != null
                    ? payload.limits().timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS;
            // Every remaining check runs concurrently against ONE shared deadline, so the whole test
            // answers well inside the frontend proxy's limit even when a model or the fallback hangs.
            // (a fallback model that wasn't installed held the request for ~47 s, the Next
            // proxy gave up at 30 s, and the wizard only saw "Something went wrong".)
            Window window = Window.open(startedNanos, timeoutSeconds);

            // ---- start everything: replies, embedding probes, fallback --------------------------------
            List<CompletableFuture<Reply>> pending = new ArrayList<>();
            List<Tool> grantedTools = new ArrayList<>();
            for (ModelSelection m : chatModels) {
                ModelConfig draft = materializer.draftModelConfig(projectId, provider, payload, m, configProvider, null);
                pending.add(startReply(agent, prompt, draft, credential.value(), m == taggedDefault, grantedTools));
            }
            List<ModelSelection> embeddingModels = enabled.stream()
                    .filter(m -> validator.kindOf(configProvider, m) == ModelKind.EMBEDDING).toList();
            List<CompletableFuture<Integer>> probes = new ArrayList<>();
            for (ModelSelection m : embeddingModels) {
                probes.add(startEmbeddingProbe(projectId, provider, payload, m, configProvider, credential.value()));
            }
            FallbackRun fallbackRun = null;
            if (payload.fallback() != null && payload.fallback().modelConfigId() != null && defaultChat != null) {
                fallbackRun = startFallback(projectId, provider, payload, defaultChat, configProvider, credential.value(),
                        agent, envId);
            }

            // ---- replies ------------------------------------------------------------------------------
            for (int i = 0; i < pending.size(); i++) {
                Reply r = await(pending.get(i), window);
                if (r.modelId() == null) {
                    r = new Reply(chatModels.get(i).id(), chatModels.get(i) == taggedDefault, r.latencyMs(), null, null, null,
                            List.of(), null, r.error());
                }
                replies.add(r);
            }
            for (Reply r : replies) {
                ModelInfo info = capabilities.describe(configProvider, r.modelId());
                addCost(cost, anyPrice, info, r.inputTokens(), r.outputTokens());
            }

            // ---- STREAMING ----------------------------------------------------------------------------
            if (!replies.isEmpty()) {
                Optional<Reply> failed = replies.stream().filter(r -> r.error() != null).findFirst();
                Optional<Reply> noTokens = replies.stream().filter(r -> r.error() == null && r.firstTokenMs() == null
                        && (r.toolCalls() == null || r.toolCalls().isEmpty())).findFirst();
                Reply shown = replies.stream().filter(Reply::isDefault).findFirst().orElse(replies.get(0));
                if (failed.isPresent()) {
                    checks.add(new Check("STREAMING", "Replies stream token by token", false,
                            failed.get().modelId() + ": " + failed.get().error()));
                } else if (noTokens.isPresent()) {
                    checks.add(new Check("STREAMING", "Replies stream token by token", false,
                            noTokens.get().modelId() + " returned no tokens"));
                } else {
                    checks.add(new Check("STREAMING", "Replies stream token by token", true,
                            shown.firstTokenMs() == null ? "tool call first" : "first token " + shown.firstTokenMs() + " ms"));
                }
            }

            // ---- TOOL_CALLS ---------------------------------------------------------------------------
            int totalCalls = 0;
            int validCalls = 0;
            for (Reply r : replies) {
                if (r.toolCalls() != null) {
                    for (ToolCallView call : r.toolCalls()) {
                        totalCalls++;
                        if (Boolean.TRUE.equals(call.validArguments())) {
                            validCalls++;
                        }
                    }
                }
            }
            if (totalCalls > 0) {
                checks.add(new Check("TOOL_CALLS", "Calls tools with valid arguments", validCalls == totalCalls,
                        validCalls + " of " + totalCalls));
            }

            // ---- EMBEDDING_DIMS -----------------------------------------------------------------------
            for (int i = 0; i < embeddingModels.size(); i++) {
                checks.add(embeddingCheck(projectId, embeddingModels.get(i), configProvider, probes.get(i), window));
            }

            // ---- FALLBACK -----------------------------------------------------------------------------
            if (fallbackRun != null) {
                checks.add(awaitFallback(fallbackRun, window, cost, anyPrice));
            }
        }

        int passedCount = (int) checks.stream().filter(Check::ok).count();
        boolean passed = passedCount == checks.size() && replies.stream().noneMatch(r -> r.error() != null);
        Set<UUID> failedEnvs = new HashSet<>();
        if (!passed && credential.environmentId() != null && !credential.usable()) {
            failedEnvs.add(credential.environmentId());
        }
        String testRunId = testRunRegistry.record(projectId, ConnectionType.LANGUAGE_MODEL, validator.hash(payload), passed,
                failedEnvs);
        if (existing != null) {
            connections.recordLastTest(existing.getId(), passed, passed ? null : envName, credential.environmentId());
        }
        Double estimated = anyPrice[0] ? Math.round(cost[0] * 1_000_000d) / 1_000_000d : null;
        return new DraftTestResult(testRunId, passed, passedCount, checks.size(), estimated, true, envName,
                agent != null ? "LIVE" : "NONE", replies, checks);
    }

    // =============================================================================================

    private AgentEntity resolveAgent(UUID projectId, DraftTestRequest request) {
        if (request.asAgentId() != null) {
            AgentEntity agent = agentRepository.findById(request.asAgentId())
                    .orElseThrow(() -> new NoSuchElementException("Agent not found: " + request.asAgentId()));
            UUID agentProject = environmentRepository.findById(agent.getEnvironmentId()).map(EnvironmentEntity::getProjectId)
                    .orElse(null);
            if (!projectId.equals(agentProject)) {
                throw new NoSuchElementException("Agent not found: " + request.asAgentId());
            }
            return agent;
        }
        // Default: the environment's (or the project's default environment's) main agent, if any.
        List<EnvironmentEntity> envs = environmentRepository.findByProjectId(projectId);
        Optional<EnvironmentEntity> env = request.environmentId() != null
                ? envs.stream().filter(e -> e.getId().equals(request.environmentId())).findFirst()
                : envs.stream().filter(EnvironmentEntity::isDefault).findFirst();
        return env.map(EnvironmentEntity::getMainAgentId).flatMap(agentRepository::findById).orElse(null);
    }

    private Check keyAccessCheck(UUID projectId, String provider, ConnectionPayload payload, ResolvedCredential credential,
                                 List<ModelSelection> enabled, UUID connectionId) {
        // A keyless endpoint (local Ollama, an unauthenticated OpenAI-compatible server) has no key to
        // accept: say what's actually checked.
        boolean keyless = !ModelConnectionSupport.requiresKey(provider)
                && (credential.value() == null || credential.value().isBlank());
        String label = keyless ? "Endpoint reachable and serves the chosen models"
                : "Key accepted and has access to chosen models";
        if (!credential.usable()) {
            return new Check("KEY_ACCESS", label, false,
                    (credential.environmentName() == null ? "" : credential.environmentName() + " · ") + credential.problem());
        }
        if (ModelConnectionSupport.requiresKey(provider) && (credential.value() == null || credential.value().isBlank())) {
            return new Check("KEY_ACCESS", label, false, "no key");
        }
        DiscoveryResult result = discoveryClient.listModels(discovery.discoveryRequest(projectId, provider, payload.baseUrl(),
                payload.apiVersion(), payload.region(), payload.cloudProject(), credential.value(), connectionId));
        if (!result.ok()) {
            return new Check("KEY_ACCESS", label, false, discovery.friendlyFailure(provider, result));
        }
        if (!result.models().isEmpty()) {
            Set<String> listed = new HashSet<>();
            result.models().forEach(m -> listed.add(m.id()));
            List<String> missing = enabled.stream().map(ModelSelection::id).filter(id -> !listed.contains(id)).toList();
            if (!missing.isEmpty()) {
                return new Check("KEY_ACCESS", label, false, "no access to " + String.join(", ", missing));
            }
        }
        return new Check("KEY_ACCESS", label, true, result.latencyMs() + " ms");
    }

    /** Starts one reply; completes with a {@link Reply} (never exceptionally). */
    private CompletableFuture<Reply> startReply(AgentEntity agent, String prompt, ModelConfig draft, String key,
                                                boolean isDefault, List<Tool> grantedToolsOut) {
        CompletableFuture<Reply> future = new CompletableFuture<>();
        long started = System.nanoTime();
        AtomicLong firstToken = new AtomicLong(-1);
        StringBuilder text = new StringBuilder();
        List<ToolCallView> toolCalls = new CopyOnWriteArrayList<>();
        try {
            if (agent != null) {
                AssemblyRequest assembly = chatExecutionService.buildDraftAssemblyRequest(agent.getId(), prompt, draft, key);
                List<Tool> tools = assembly.grantedTools() == null ? List.of() : assembly.grantedTools();
                synchronized (grantedToolsOut) {
                    if (grantedToolsOut.isEmpty()) {
                        grantedToolsOut.addAll(tools);
                    }
                }
                Assistant assistant = agentAssembler.assemble(assembly);
                assistant.chat(prompt)
                        .onPartialResponse(token -> {
                            firstToken.compareAndSet(-1, elapsedMs(started));
                            text.append(token);
                        })
                        .onRetrieved((List<Content> ignored) -> { })
                        .beforeToolExecution((BeforeToolExecution before) ->
                                toolCalls.add(toolCallView(before.request(), tools)))
                        .onToolExecuted((ToolExecution ignored) -> { })
                        .onCompleteResponse(response -> future.complete(reply(draft, isDefault, started, firstToken, text,
                                toolCalls, response, null)))
                        .onError(error -> future.complete(reply(draft, isDefault, started, firstToken, text, toolCalls, null,
                                error)))
                        .start();
            } else {
                StreamingChatModel model = chatModelFactory.createStreamingChatModel(draft, key);
                model.chat(prompt, new StreamingChatResponseHandler() {
                    @Override
                    public void onPartialResponse(String token) {
                        firstToken.compareAndSet(-1, elapsedMs(started));
                        text.append(token);
                    }

                    @Override
                    public void onCompleteResponse(ChatResponse response) {
                        future.complete(reply(draft, isDefault, started, firstToken, text, toolCalls, response, null));
                    }

                    @Override
                    public void onError(Throwable error) {
                        future.complete(reply(draft, isDefault, started, firstToken, text, toolCalls, null, error));
                    }
                });
            }
        } catch (Exception e) {
            future.complete(reply(draft, isDefault, started, firstToken, text, toolCalls, null, e));
        }
        return future;
    }

    private Reply reply(ModelConfig draft, boolean isDefault, long started, AtomicLong firstToken, StringBuilder text,
                        List<ToolCallView> toolCalls, ChatResponse response, Throwable error) {
        TokenUsage usage = response == null ? null : response.tokenUsage();
        String body = text.length() > 0 ? text.toString()
                : response != null && response.aiMessage() != null ? response.aiMessage().text() : null;
        if (body != null && body.length() > MAX_TEXT) {
            body = body.substring(0, MAX_TEXT) + "…";
        }
        return new Reply(draft.modelName(), isDefault, elapsedMs(started), firstToken.get() < 0 ? null : firstToken.get(),
                usage == null ? null : usage.inputTokenCount(), usage == null ? null : usage.outputTokenCount(),
                List.copyOf(toolCalls), body, error == null ? null : ProviderErrors.humanReadable(error, objectMapper));
    }

    /**
     * When every check started after KEY_ACCESS must have answered (a {@link System#nanoTime()}
     * instant): {@code min(timeoutSeconds, MAX_CHECK_SECONDS)} from now, but never past
     * {@code TEST_BUDGET_SECONDS} after the request started — and always at least
     * {@code MIN_CHECK_SECONDS} from now, so a slow KEY_ACCESS doesn't leave zero time for the rest.
     */
    static long checksDeadline(long startedNanos, long nowNanos, int timeoutSeconds) {
        long perCheck = nowNanos + TimeUnit.SECONDS.toNanos(Math.max(1, Math.min(timeoutSeconds, MAX_CHECK_SECONDS)));
        long budget = startedNanos + TimeUnit.SECONDS.toNanos(TEST_BUDGET_SECONDS);
        long floor = nowNanos + TimeUnit.SECONDS.toNanos(MIN_CHECK_SECONDS);
        return Math.max(Math.min(perCheck, budget), Math.min(floor, perCheck));
    }

    /**
     * The shared time window of the concurrent checks: they all started at {@code started} and must
     * have answered by {@code deadline} (both {@link System#nanoTime()} instants).
     */
    record Window(long started, long deadline) {

        static Window open(long requestStartedNanos, int timeoutSeconds) {
            long now = System.nanoTime();
            return new Window(now, checksDeadline(requestStartedNanos, now, timeoutSeconds));
        }

        long remainingMillis() {
            return Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
        }

        long elapsedMillis() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        }

        /** "timed out after 20 s": the window's full length, which is what the check was given. */
        String timedOut() {
            return "timed out after " + Math.max(1, Math.round((deadline - started) / 1e9)) + " s";
        }

        /** Waits for {@code future} until the deadline; throws {@link TimeoutException} past it. */
        <T> T await(CompletableFuture<T> future) throws Exception {
            return future.get(remainingMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private static Reply await(CompletableFuture<Reply> future, Window window) {
        try {
            return window.await(future);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new Reply(null, false, window.elapsedMillis(), null, null, null, List.of(), null, window.timedOut());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Reply(null, false, null, null, null, null, List.of(), null, "interrupted");
        } catch (Exception e) {
            return new Reply(null, false, null, null, null, null, List.of(), null, "failed");
        }
    }

    /**
     * {@code lookup-order(order_id: "4821")} style preview and an argument sanity check: the
     * arguments are a JSON object, and every {@code required} property of the tool's schema is
     * present, except parameters bound to a non-AGENT source, which the model never sees.
     */
    ToolCallView toolCallView(ToolExecutionRequest request, List<Tool> tools) {
        String args = request.arguments() == null ? "" : request.arguments();
        JsonNode parsed;
        try {
            parsed = args.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(args);
        } catch (Exception e) {
            return new ToolCallView(request.name(), truncate(args), false);
        }
        if (!parsed.isObject()) {
            return new ToolCallView(request.name(), truncate(args), false);
        }
        StringBuilder preview = new StringBuilder();
        parsed.fields().forEachRemaining(e -> {
            if (preview.length() > 0) {
                preview.append(", ");
            }
            preview.append(e.getKey()).append(": ").append(e.getValue().toString());
        });
        boolean valid = true;
        Optional<Tool> tool = tools.stream().filter(t -> request.name() != null && request.name().equals(t.slug())).findFirst();
        if (tool.isPresent() && tool.get().jsonSchema() != null) {
            Set<String> hidden = ToolParamBindingResolver.nonAgentParamNames(tool.get().paramBindings());
            for (JsonNode required : tool.get().jsonSchema().path("required")) {
                String name = required.asText();
                if (!hidden.contains(name) && !parsed.has(name)) {
                    valid = false;
                }
            }
        }
        return new ToolCallView(request.name(), truncate(preview.toString()), valid);
    }

    /** One real embed call, off the request thread; completes with the vector length. */
    private CompletableFuture<Integer> startEmbeddingProbe(UUID projectId, String provider, ConnectionPayload payload,
                                                           ModelSelection model, Provider configProvider, String key) {
        try {
            ModelConfig draft = materializer.draftModelConfig(projectId, provider, payload, model, configProvider, null);
            EmbeddingModel embeddingModel = embeddingModelFactory.createEmbeddingModel(draft, key);
            return CompletableFuture.supplyAsync(
                    () -> embeddingModel.embed("Embedding dimension probe").content().vector().length, checkExecutor);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private Check embeddingCheck(UUID projectId, ModelSelection model, Provider configProvider,
                                 CompletableFuture<Integer> probe, Window window) {
        ModelInfo info = capabilities.describe(configProvider, model.id());
        String failedLabel = "Embedding model " + model.id() + " returns vectors";
        int dims;
        try {
            dims = window.await(probe);
        } catch (TimeoutException e) {
            probe.cancel(true);
            return new Check("EMBEDDING_DIMS", failedLabel, false, window.timedOut());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Check("EMBEDDING_DIMS", failedLabel, false, "interrupted");
        } catch (Exception e) {
            return new Check("EMBEDDING_DIMS", failedLabel, false, ProviderErrors.humanReadable(unwrap(e), objectMapper));
        }
        String label = "Embedding returns " + dims + " dimensions";
        if (info.dimensions() != null && info.dimensions() != dims) {
            // Not a failure on its own (many providers support shortened vectors); just say so.
            label += " (registry says " + info.dimensions() + ")";
        }
        // KB indexes built with this same model must keep matching, or retrieval breaks silently.
        List<KnowledgeBaseEntity> mismatched = new ArrayList<>();
        List<KnowledgeBaseEntity> matched = new ArrayList<>();
        for (KnowledgeBaseEntity kb : kbsUsingModel(projectId, configProvider, model.id())) {
            if (kb.getEmbeddingDimension() == null) {
                continue;
            }
            (kb.getEmbeddingDimension() == dims ? matched : mismatched).add(kb);
        }
        if (!mismatched.isEmpty()) {
            KnowledgeBaseEntity kb = mismatched.get(0);
            return new Check("EMBEDDING_DIMS", label, false,
                    "knowledge base " + kb.getSlug() + " is indexed at " + kb.getEmbeddingDimension() + ": reindex needed");
        }
        String detail = matched.isEmpty() ? model.id() : "matches " + matched.get(0).getSlug() + " index"
                + (matched.size() > 1 ? " (+" + (matched.size() - 1) + ")" : "");
        return new Check("EMBEDDING_DIMS", label, true, detail);
    }

    private List<KnowledgeBaseEntity> kbsUsingModel(UUID projectId, Provider configProvider, String modelId) {
        List<UUID> envIds = environmentRepository.findByProjectId(projectId).stream().map(EnvironmentEntity::getId).toList();
        if (envIds.isEmpty()) {
            return List.of();
        }
        List<KnowledgeBaseEntity> out = new ArrayList<>();
        for (KnowledgeBaseEntity kb : knowledgeBaseRepository.findByEnvironmentIdIn(envIds)) {
            if (kb.getEmbeddingModelConfigId() == null) {
                continue;
            }
            modelConfigRepository.findById(kb.getEmbeddingModelConfigId())
                    .filter(mc -> modelId.equals(mc.getModelName()) && sameFamily(mc.getProvider(), configProvider))
                    .ifPresent(mc -> out.add(kb));
        }
        return out;
    }

    private static boolean sameFamily(Provider a, Provider b) {
        if (a == b) {
            return true;
        }
        Set<Provider> openAiCompatible = Set.of(Provider.OLLAMA, Provider.OPENAI_COMPATIBLE);
        return openAiCompatible.contains(a) && openAiCompatible.contains(b);
    }

    /** A started fallback check: its label (known up front), the fallback row and the pending response. */
    private record FallbackRun(String label, ModelConfigEntity fallback, CompletableFuture<ChatResponse> done) {
    }

    /**
     * "Fallback to Ollama (local) · llama3.3 works when Ollama times out": the fallback is named by
     * its connection AND model, since two connections of the same provider are easy to confuse.
     */
    static String fallbackLabel(String fallbackConnectionName, String fallbackModel, String thisName) {
        String target = fallbackConnectionName == null || fallbackConnectionName.equals(fallbackModel)
                ? fallbackModel : fallbackConnectionName + " · " + fallbackModel;
        return "Fallback to " + target + " works when " + thisName + " times out";
    }

    private FallbackRun startFallback(UUID projectId, String provider, ConnectionPayload payload, ModelSelection primary,
                                      Provider configProvider, String key, AgentEntity agent, UUID envId) {
        UUID fallbackId = payload.fallback().modelConfigId();
        ModelConfigEntity fallback = modelConfigRepository.findById(fallbackId)
                .orElseThrow(() -> new IllegalArgumentException("Fallback model not found: " + fallbackId));
        String fallbackConnection = fallback.getModelConnectionId() == null ? null
                : modelConnectionRepository.findById(fallback.getModelConnectionId()).map(ModelConnectionEntity::getName)
                        .orElse(null);
        String thisName = validator.nameOrDefault(payload.name(), provider);
        String label = fallbackLabel(fallbackConnection, fallback.getModelName(), thisName);
        ModelConfig primaryDraft = materializer.draftModelConfig(projectId, provider, payload, primary, configProvider, fallbackId);
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        try {
            if (agent != null) {
                AssemblyRequest base = chatExecutionService.buildDraftAssemblyRequest(agent.getId(), FALLBACK_PROMPT,
                        primaryDraft, key);
                fallbackExecutor.chatSimulatingPrimaryFailure(base, FALLBACK_PROMPT,
                        new TimeoutException("simulated timeout of " + primary.id()), new ChatCallbacks() {
                            @Override public void onPartialResponse(String token) { }
                            @Override public void onRetrieved(List<Content> contents) { }
                            @Override public void beforeToolExecution(BeforeToolExecution before) { }
                            @Override public void onToolExecuted(ToolExecution toolExecution) { }
                            @Override public void onCompleteResponse(ChatResponse response) { done.complete(response); }
                            @Override public void onFinalError(Throwable error) { done.completeExceptionally(error); }
                        });
            } else {
                // No agent to assemble: call the fallback model directly with its own per-environment key,
                // off the request thread so the shared deadline bounds it.
                ModelConfig fallbackConfig = new ModelConfig(fallback.getId(), fallback.getProjectId(), fallback.getProvider(),
                        fallback.getModelName(), fallback.getParams(), fallback.getApiKeyId(), null, 1, 0, 1.0);
                String fallbackKey = credentialResolver.resolveApiKey(fallback, envId);
                var chatModel = chatModelFactory.createChatModel(fallbackConfig, fallbackKey);
                CompletableFuture.supplyAsync(() -> chatModel.chat(ChatRequest.builder()
                                .messages(UserMessage.from(FALLBACK_PROMPT)).build()), checkExecutor)
                        .whenComplete((response, error) -> {
                            if (error != null) {
                                done.completeExceptionally(error);
                            } else {
                                done.complete(response);
                            }
                        });
            }
        } catch (Exception e) {
            done.completeExceptionally(e);
        }
        return new FallbackRun(label, fallback, done);
    }

    private Check awaitFallback(FallbackRun run, Window window, double[] cost, boolean[] anyPrice) {
        try {
            ChatResponse response = window.await(run.done());
            TokenUsage usage = response.tokenUsage();
            if (usage != null) {
                addCost(cost, anyPrice, capabilities.describe(run.fallback().getProvider(), run.fallback().getModelName()),
                        usage.inputTokenCount(), usage.outputTokenCount());
            }
            return new Check("FALLBACK", run.label(), true, "simulated");
        } catch (TimeoutException e) {
            run.done().cancel(true);
            return new Check("FALLBACK", run.label(), false, "fallback " + window.timedOut());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Check("FALLBACK", run.label(), false, "interrupted");
        } catch (Exception e) {
            Throwable cause = unwrap(e);
            log.info("Fallback check failed for connection draft: {}", cause.toString());
            return new Check("FALLBACK", run.label(), false, ProviderErrors.humanReadable(cause, objectMapper));
        }
    }

    private static Throwable unwrap(Throwable e) {
        Throwable t = e;
        while ((t instanceof ExecutionException || t instanceof CompletionException)
                && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    static void addCost(double[] cost, boolean[] anyPrice, ModelInfo info, Integer in, Integer out) {
        if (info.inputUsdPerMillion() == null) {
            return;
        }
        anyPrice[0] = true;
        cost[0] += (in == null ? 0 : in) * info.inputUsdPerMillion() / 1_000_000d;
        if (info.outputUsdPerMillion() != null) {
            cost[0] += (out == null ? 0 : out) * info.outputUsdPerMillion() / 1_000_000d;
        }
    }

    private static long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private static String truncate(String s) {
        return s.length() > MAX_ARGS_PREVIEW ? s.substring(0, MAX_ARGS_PREVIEW) + "…" : s;
    }

    /** Unused-parameter guard for maps in records (keeps imports honest). */
    @SuppressWarnings("unused")
    private static Map<String, Object> none() {
        return Map.of();
    }
}
