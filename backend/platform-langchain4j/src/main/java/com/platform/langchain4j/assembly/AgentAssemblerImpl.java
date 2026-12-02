package com.platform.langchain4j.assembly;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.domain.Agent;
import com.platform.domain.KnowledgeBase;
import com.platform.domain.Tool;
import com.platform.domain.SubagentEdgeMode;
import com.platform.langchain4j.ExecutionContext;
import com.platform.langchain4j.cache.PromptCacheConfig;
import com.platform.langchain4j.guard.ToolAccessContext;
import com.platform.langchain4j.memory.SystemFirstChatMemory;
import com.platform.langchain4j.observability.TracingQueryTransformer;
import com.platform.langchain4j.prompt.PromptLayer;
import com.platform.langchain4j.prompt.PromptSection;
import com.platform.langchain4j.prompt.SystemPromptComposer;
import com.platform.langchain4j.retrieval.KnowledgeRetrieverFactory;
import com.platform.langchain4j.routing.RoutingTools;
import com.platform.langchain4j.routing.TurnRouting;
import com.platform.langchain4j.runtime.AgentRuntimeOptions;
import com.platform.langchain4j.runtime.AgentSkillOptions;
import com.platform.langchain4j.runtime.DirectToolChatModel;
import com.platform.langchain4j.runtime.DirectToolOptions;
import com.platform.langchain4j.guardrail.DraftSafeTokenStream;
import com.platform.langchain4j.guardrail.GuardrailVerifierModelResolver;
import com.platform.langchain4j.guardrail.ReplyCheckOutputGuardrail;
import com.platform.langchain4j.guardrail.SecretLeakageOutputGuardrail;
import com.platform.langchain4j.runtime.ReplyGuardrailOptions;
import com.platform.langchain4j.observability.AgentInvocationCompletedListener;
import com.platform.langchain4j.observability.AgentInvocationErrorListener;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.langchain4j.observability.AgentInvocationStartedListener;
import com.platform.langchain4j.observability.ToolSpanDecorator;
import com.platform.langchain4j.observability.TracingContentRetriever;
import com.platform.langchain4j.observability.TraceRecorderPort;
import com.platform.langchain4j.retrieval.RetrievalAugmentorFactory;
import com.platform.langchain4j.skills.AgentSkills;
import com.platform.langchain4j.skills.SkillsPort;
import com.platform.langchain4j.tool.DelegatingSubagentTool;
import com.platform.langchain4j.variables.ToolVariablesPort;
import com.platform.langchain4j.variables.VariableResolver;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.internal.DefaultExecutorProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.ToolExecutor;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Component
public class AgentAssemblerImpl implements AgentAssembler {

    private final ChatModelFactory chatModelFactory;
    private final ToolSpecFactory toolSpecFactory;
    private final KnowledgeRetrieverFactory knowledgeRetrieverFactory;
    private final RetrievalAugmentorFactory retrievalAugmentorFactory;
    // AiService-level (agent-invocation + tool-execution) tracing spans, complementing the
    // per-LLM-call spans ChatModelFactoryImpl already attaches at the model level — see
    // com.platform.langchain4j.observability's package for what these emit and why.
    private final AgentInvocationStartedListener agentInvocationStartedListener;
    private final AgentInvocationCompletedListener agentInvocationCompletedListener;
    private final AgentInvocationErrorListener agentInvocationErrorListener;
    // Wraps every tool executor in a TOOL span (null in unit tests that construct this directly).
    private final ToolSpanDecorator toolSpanDecorator;
    // Lets the assembled Assistant wrapper (see assemble()'s final return) stash the about-to-start
    // invocation's conversationId for AgentInvocationStartedListener to pick back up — the
    // delegation-boundary trace-nesting fix; see AgentInvocationSpanRegistry's javadoc for why this
    // is necessary (ambient OTel Context does not survive LangChain4j's own thread hop before a
    // delegate_to_* tool call is dispatched).
    private final AgentInvocationSpanRegistry agentInvocationSpanRegistry;
    // Only used to resolve {{state.*}}/{{vars.*}} in agent.instructionsText() (assemble()) and in
    // a granted tool's descriptionOverride (addGrantedTools) — see this class's "never templated"
    // gap closure in the variable-templating plan. Never used for `input`: there is no "this call's
    // arguments" concept at prompt-assembly time, before any tool call has happened.
    private final ToolVariablesPort toolVariablesPort;
    // Lets addDelegationTools() give each DelegatingSubagentTool a way to record its child agent's
    // OWN tool calls as real trace rows — see TraceRecorderPort's javadoc for the gap this closes.
    private final TraceRecorderPort traceRecorderPort;
    /** Library skills + loaded-skill memory (runtime.skills, docs/skills.md); optional. */
    private final ObjectProvider<SkillsPort> skillsPort;
    /** Optional platform built-ins (e.g. request_human_handoff), in bean order. */
    private final ObjectProvider<BuiltinToolProvider> builtinToolProviders;
    /** Grounding verifier model (optional; absent = the grounding check fails open). */
    private final ObjectProvider<GuardrailVerifierModelResolver> verifierModelResolver;

    public AgentAssemblerImpl(
            ChatModelFactory chatModelFactory,
            ToolSpecFactory toolSpecFactory,
            KnowledgeRetrieverFactory knowledgeRetrieverFactory,
            RetrievalAugmentorFactory retrievalAugmentorFactory,
            AgentInvocationStartedListener agentInvocationStartedListener,
            AgentInvocationCompletedListener agentInvocationCompletedListener,
            AgentInvocationErrorListener agentInvocationErrorListener,
            ToolSpanDecorator toolSpanDecorator,
            AgentInvocationSpanRegistry agentInvocationSpanRegistry,
            ToolVariablesPort toolVariablesPort,
            TraceRecorderPort traceRecorderPort,
            ObjectProvider<SkillsPort> skillsPort,
            ObjectProvider<BuiltinToolProvider> builtinToolProviders,
            ObjectProvider<GuardrailVerifierModelResolver> verifierModelResolver) {
        this.skillsPort = skillsPort;
        this.builtinToolProviders = builtinToolProviders;
        this.verifierModelResolver = verifierModelResolver;
        this.chatModelFactory = chatModelFactory;
        this.toolSpecFactory = toolSpecFactory;
        this.knowledgeRetrieverFactory = knowledgeRetrieverFactory;
        this.retrievalAugmentorFactory = retrievalAugmentorFactory;
        this.agentInvocationStartedListener = agentInvocationStartedListener;
        this.agentInvocationCompletedListener = agentInvocationCompletedListener;
        this.agentInvocationErrorListener = agentInvocationErrorListener;
        this.toolSpanDecorator = toolSpanDecorator;
        this.agentInvocationSpanRegistry = agentInvocationSpanRegistry;
        this.toolVariablesPort = toolVariablesPort;
        this.traceRecorderPort = traceRecorderPort;
    }

    /** Span attribute listing library skill slugs an agent references that no longer exist (skipped). */
    public static final String SKILLS_MISSING_ATTRIBUTE = "platform.skills.missing";

    @Override
    public Assistant assemble(AssemblyRequest request) {
        return assemble(request, null);
    }

    @Override
    public Assistant assemble(AssemblyRequest request, FinalCallRecorder recorder) {
        Agent agent = request.agent();

        // Resolved once per turn, before assembly — {{state.*}}/{{vars.*}} only (no `input`: there's
        // no "this call's arguments" concept yet at prompt-assembly time). This reflects state as of
        // turn-start; LangChain4j's systemMessageProvider isn't re-invoked after each tool call, so a
        // mid-turn state.set(...) from a JAVASCRIPT tool is NOT reflected in the same turn's prompt.
        JsonNode turnState = loadTurnState(request.conversationId());
        JsonNode turnVars = loadTurnVars(agent.environmentId());
        // {{system.*}} is computed fresh for this message (conversation clock read now). A section that
        // references it is per-conversation, so composeStablePrefix moves it after the stable prefix.
        JsonNode turnSystem = loadTurnSystem(request.conversationId(), agent.environmentId());
        String resolvedInstructions = composeSystemPrompt(request, turnState, turnVars, turnSystem);

        Map<ToolSpecification, ToolExecutor> toolMap = new LinkedHashMap<>();
        Set<String> immediateReturnToolNames = new LinkedHashSet<>();
        addGrantedTools(request, toolMap, turnState, turnVars, turnSystem);
        addDelegationTools(request, toolMap, turnState, turnVars, immediateReturnToolNames);
        addBuiltinTools(request, toolMap);
        AgentRuntimeOptions runtimeOptions = AgentRuntimeOptions.lenient(agent.runtime());
        if (runtimeOptions.isDirectTool() && toolMap.keySet().stream()
                .noneMatch(spec -> spec.name().equals(runtimeOptions.directTool().tool()))) {
            throw new IllegalStateException("Direct-tool agent '" + agent.slug() + "' calls tool '"
                    + runtimeOptions.directTool().tool() + "', which is not available to it (grant the tool, or "
                    + "enable the built-in it names).");
        }

        // Key that ties this assembly's LLM-call spans to its agent.invoke span in
        // AgentInvocationSpanRegistry. A turn without a persisted conversation (the model-connection
        // draft test) still needs one, or its generations become separate root traces.
        UUID traceKey = request.conversationId() != null ? request.conversationId() : UUID.randomUUID();
        if (toolSpanDecorator != null) {
            Map<ToolSpecification, ToolExecutor> traced = new LinkedHashMap<>();
            toolMap.forEach((spec, executor) -> traced.put(spec, toolSpanDecorator.decorate(spec, executor, traceKey)));
            toolMap = traced;
        }
        // Skills (runtime.skills): after tool decoration, so a skill-scoped tool keeps its TOOL span.
        AgentSkills agentSkills = buildSkills(request, runtimeOptions, toolMap);
        String systemPrompt = agentSkills == null ? resolvedInstructions : withSkills(resolvedInstructions, agentSkills);
        // Reply checks (runtime.guardrails, docs/reply-guardrails.md): off unless configured; a direct-tool
        // agent's reply is scripted, so it is never checked. They re-prompt from the recorded final request,
        // so an assembly without a caller-supplied recorder gets its own.
        FinalCallRecorder effectiveRecorder = recorder;
        ReplyCheckOutputGuardrail replyChecks = null;
        if (runtimeOptions.hasReplyGuardrails() && !runtimeOptions.isDirectTool()) {
            if (effectiveRecorder == null) {
                effectiveRecorder = new FinalCallRecorder();
            }
            replyChecks = replyChecks(request, runtimeOptions.guardrails(), effectiveRecorder, traceKey,
                    toolMap.keySet().stream().map(ToolSpecification::name).toList());
            effectiveRecorder.replyChecks(replyChecks);
        }
        StreamingChatModel streamingModel = runtimeOptions.isDirectTool()
                ? directToolModel(request, runtimeOptions.directTool())
                : chatModelFactory.createStreamingChatModel(request.modelConfig(), request.decryptedApiKey(), traceKey);
        AiServices<Assistant> builder = AiServices.builder(Assistant.class)
                .streamingChatModel(recordedModel(effectiveRecorder, NullTextCompletions.normalize(streamingModel)))
                .systemMessageProvider(chatMemoryId -> systemPrompt)
                // transfer_to_* / return_to_caller end the hop right after the call (see RoutingTools).
                .tools(toolMap, immediateReturnToolNames)
                // Prompt caching on: keep the system message at messages[0] on every turn (see
                // SystemFirstChatMemory). Off: the memory as given, so message order is unchanged.
                .chatMemory(PromptCacheConfig.fromParams(
                        request.modelConfig() == null ? null : request.modelConfig().params()).enabled()
                        ? SystemFirstChatMemory.wrap(request.chatMemory())
                        : request.chatMemory())
                // Defense in depth beyond ToolAccessGuard's tool-call ACL: scrub any credential-shaped
                // substring (an upstream API key echoed back by an HTTP/MCP tool response, e.g.) out of
                // the model's final text before it reaches the end user or a parent agent's context.
                // See SecretLeakageOutputGuardrail's javadoc for the specific risk this addresses.
                // Reply checks run after redaction, on the redacted draft.
                .outputGuardrails(replyChecks == null
                        ? List.of(new SecretLeakageOutputGuardrail())
                        : List.of(new SecretLeakageOutputGuardrail(), replyChecks))
                .registerListeners(List.<AiServiceListener<?>>of(
                        agentInvocationStartedListener,
                        agentInvocationCompletedListener,
                        agentInvocationErrorListener))
                // LangChain4j always runs tool execution (and, for a streaming call, the
                // post-tool-result continuation of the chat loop) via CompletableFuture.supplyAsync
                // against ToolService's own executor — DefaultExecutorProvider.getDefaultExecutor()
                // when this method is never called (confirmed by decompiling
                // AiServiceStreamingResponseHandler/ToolService: this is NOT new concurrency this
                // call introduces, the async hop already existed unconditionally). That's a genuine
                // cross-thread hop, and it silently broke OpenTelemetry's ambient
                // Context/Scope propagation for the LLM call that follows a tool result — the
                // pre-tool-call LLM span nested correctly under agent.invoke (same thread as
                // AgentInvocationStartedListener's Scope), but the post-tool-call LLM span kept
                // landing as its own disconnected root trace in the trace backend (Arize Phoenix at
                // the time this was found; the same context-propagation bug would affect any OTel
                // consumer), on a different thread from ToolService's executor.
                // Context.taskWrapping(...) is OpenTelemetry's own
                // documented fix for exactly this: it captures the ambient Context at submission
                // time and restores it when the task actually runs on the executor's thread, with no
                // change to the executor's actual threading/pooling behavior.
                .executeToolsConcurrently(Context.taskWrapping(DefaultExecutorProvider.getDefaultExecutor()));

        if (agentSkills != null) {
            builder = builder.toolProvider(agentSkills.toolProvider());
        }

        // RAG best practice (docs.langchain4j.dev/tutorials/rag): plug in a RetrievalAugmentor
        // instead of a bare ContentRetriever so multi-turn follow-up questions get compressed into
        // standalone queries before embedding, and — when more than one KB is linked — results get
        // routed/fused instead of naively concatenated. See RetrievalAugmentorFactory's javadoc.
        List<ContentRetriever> retrievers = buildRetrievers(request);
        if (agentInvocationSpanRegistry != null) {
            retrievers = TracingContentRetriever.wrapAll(retrievers, request.linkedKnowledgeBases(), agentInvocationSpanRegistry, traceKey);
        }
        if (!retrievers.isEmpty() && !runtimeOptions.isDirectTool()) {
            // runtime.retrieval.queryTransform: the agent's contextual rewrite replaces the default
            // compressing transformer (which would otherwise run on the turn's own model).
            ChatModel queryCompressionModel = request.queryTransformer() != null ? null
                    : chatModelFactory.createChatModel(request.modelConfig(), request.decryptedApiKey(), traceKey);
            RetrievalAugmentor retrievalAugmentor = request.queryTransformer() != null
                    ? retrievalAugmentorFactory.create(retrievers, queryCompressionModel,
                            new TracingQueryTransformer(
                                    request.queryTransformer(), agentInvocationSpanRegistry, traceKey))
                    : retrievalAugmentorFactory.create(retrievers, queryCompressionModel);
            builder = builder.retrievalAugmentor(retrievalAugmentor);
        }

        Assistant rawAssistant = builder.build();
        // Only approved text is streamed: LangChain4j replays the buffered DRAFT tokens after the output
        // guardrails (a redacted secret or a rewritten reply would otherwise still reach the client).
        ReplyCheckOutputGuardrail checks = replyChecks;
        Supplier<TokenUsage> extraUsage =
                checks == null ? null : checks::drainExtraUsage;
        UUID conversationId = traceKey;
        AgentInvocationSpanRegistry.StartingInvocation startingInvocation = new AgentInvocationSpanRegistry.StartingInvocation(
                conversationId, agent.environmentId(), agent.id(), agent.slug());
        // Wrap rather than return rawAssistant directly: this is the one place that reliably knows
        // both "which conversation is this" AND runs on the exact thread/call that triggers
        // AiServiceStartedEvent (that event fires synchronously inside chat(), before it returns the
        // TokenStream — confirmed by decompiling DefaultAiServices's dynamic-proxy invoke()) — see
        // AgentInvocationSpanRegistry's javadoc for why this same-thread hand-off is what makes the
        // delegation-boundary trace-nesting fix safe despite being ThreadLocal-based.
        return new Assistant() {
            @Override
            public TokenStream chat(String userMessage) {
                agentInvocationSpanRegistry.setStartingInvocation(startingInvocation);
                try {
                    return DraftSafeTokenStream.wrap(rawAssistant.chat(userMessage), extraUsage);
                } finally {
                    agentInvocationSpanRegistry.clearStartingConversationId();
                }
            }

            @Override
            public TokenStream chatWithContents(
                    List<Content> contents) {
                agentInvocationSpanRegistry.setStartingInvocation(startingInvocation);
                try {
                    return DraftSafeTokenStream.wrap(rawAssistant.chatWithContents(contents), extraUsage);
                } finally {
                    agentInvocationSpanRegistry.clearStartingConversationId();
                }
            }
        };
    }

    /**
     * The agent's skills for this turn, or null (no {@code runtime.skills}, a direct-tool agent, or
     * no skills port). Library slugs resolve in the agent's environment (unknown ones are skipped);
     * inline skills are taken as written.
     */
    AgentSkills buildSkills(AssemblyRequest request, AgentRuntimeOptions runtimeOptions,
                                                           Map<ToolSpecification, ToolExecutor> toolMap) {
        if (!runtimeOptions.hasSkills() || runtimeOptions.isDirectTool()) {
            return null;
        }
        AgentSkillOptions options = runtimeOptions.skills();
        Map<String, SkillsPort.ResolvedSkill> library = new HashMap<>();
        SkillsPort skills = skillsPort.getIfAvailable();
        if (skills != null && !options.librarySlugs().isEmpty()) {
            skills.resolve(request.agent().environmentId(), options.librarySlugs()).forEach(s -> library.put(s.name(), s));
        }
        List<SkillsPort.ResolvedSkill> resolved = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (AgentSkillOptions.Item item : options.items()) {
            if (item instanceof AgentSkillOptions.Inline inline) {
                resolved.add(new SkillsPort.ResolvedSkill(
                        inline.name(), inline.description(), inline.content(), Map.of(), List.of()));
            } else if (library.containsKey(item.name())) {
                resolved.add(library.get(item.name()));
            } else {
                missing.add(item.name());
            }
        }
        if (!missing.isEmpty()) {
            // Saving rejects unknown slugs; a skill removed from the library afterwards is skipped
            // here, visibly: logged and recorded on the current (agent/LLM) span.
            LoggerFactory.getLogger(AgentAssemblerImpl.class)
                    .warn("Agent {} references skills not in its environment's library, skipped: {}", request.agent().slug(), missing);
            Span.current().setAttribute(
                    AttributeKey.stringArrayKey(SKILLS_MISSING_ATTRIBUTE), missing);
        }
        UUID conversationId = request.conversationId();
        Set<String> loaded = skills == null || conversationId == null ? Set.of() : skills.loadedSkills(conversationId);
        return AgentSkills.build(resolved, options.scopeTools(), toolMap, loaded,
                skills == null || conversationId == null ? null : name -> skills.markLoaded(conversationId, name));
    }

    /**
     * The rendered system prompt plus the skills block — appended <b>after</b> rendering, never
     * passed through {@link VariableResolver}, so {@code {{x}}} inside a skill stays literal (7c).
     */
    static String withSkills(String renderedSystemPrompt, AgentSkills skills) {
        String base = renderedSystemPrompt == null ? "" : renderedSystemPrompt;
        return base.isBlank() ? skills.promptBlock() : base + "\n\n" + skills.promptBlock();
    }

    JsonNode loadTurnState(UUID conversationId) {
        return toolVariablesPort == null ? null : toolVariablesPort.loadConversationState(conversationId);
    }

    JsonNode loadTurnVars(UUID environmentId) {
        return toolVariablesPort == null ? null : toolVariablesPort.loadEnvironmentVariables(environmentId);
    }

    JsonNode loadTurnSystem(UUID conversationId, UUID environmentId) {
        return toolVariablesPort == null ? null : toolVariablesPort.loadSystemVariables(conversationId, environmentId);
    }

    // Package-private (not private) so AgentAssemblerImplTest can exercise the instructions-templating
    // wiring directly, without standing up a full AiServices instance (assemble() needs a real/mocked
    // ChatModelFactory that this resolution logic doesn't touch).
    String resolveInstructions(Agent agent, JsonNode state, JsonNode vars) {
        return resolveInstructions(agent, state, vars, null);
    }

    /**
     * Note on prompt caching: a {@code {{system.*}}} placeholder in the instructions makes the
     * system prompt differ per message (the clock moves), which defeats a cached stable prefix.
     * Put per-message values in tool templates/bindings or function context instead where caching
     * matters (see docs/system-variables.md).
     */
    String resolveInstructions(Agent agent, JsonNode state, JsonNode vars, JsonNode system) {
        return VariableResolver.render(agent.instructionsText(), null, state, vars, system);
    }

    /**
     * The system prompt: the agent's instructions plus the shared instructions / guardrails inherited
     * down the delegate/transfer chain ({@code executionContext.ancestorLayers()} + this agent) and the
     * hop's conversation sections, in {@link SystemPromptComposer}'s fixed order. {@code {{input.*}}}
     * resolves against the hop's routing prompt input (e.g. {@code input.reason} after a transfer).
     */
    String composeSystemPrompt(AssemblyRequest request, JsonNode state, JsonNode vars) {
        return composeSystemPrompt(request, state, vars, null);
    }

    /**
     * {@link #composeSystemPrompt(AssemblyRequest, JsonNode, JsonNode)} with {@code system.*}. Uses
     * {@link SystemPromptComposer#composeStablePrefix}: sections referencing {@code state.*}/{@code input.*}/
     * {@code system.*} and the hop's routing note go last, so the prompt-cacheable prefix stays
     * byte-identical across conversations and messages (docs/prompt-caching.md).
     */
    String composeSystemPrompt(AssemblyRequest request, JsonNode state, JsonNode vars, JsonNode system) {
        Agent agent = request.agent();
        List<PromptLayer> chain = new ArrayList<>();
        if (request.executionContext() != null) {
            chain.addAll(request.executionContext().ancestorLayers());
        }
        chain.add(PromptLayer.of(agent));
        TurnRouting routing = request.routing();
        JsonNode promptInput = routing == null ? null : routing.promptInput();
        List<PromptSection> sections =
                routing == null || routing.conversationSections() == null ? List.of() : routing.conversationSections();
        return SystemPromptComposer.composeStablePrefix(agent.instructionsText(), chain, sections,
                template -> VariableResolver.render(template, promptInput, state, vars, system));
    }

    /**
     * The scripted model of a {@code runtime.directTool} agent. Templates see {@code input.message} (the
     * caller's text: the user message, or a delegated task), the routing prompt input (e.g.
     * {@code input.reason}) and, for the reply, {@code input.toolResult}; {@code state}/{@code vars} are
     * loaded fresh at render time so state written by the tool is visible to the reply.
     */
    private DirectToolChatModel directToolModel(AssemblyRequest request, DirectToolOptions options) {
        ObjectNode baseInput = JsonNodeFactory.instance.objectNode();
        if (request.executionContext() != null) {
            Map<String, JsonNode> caller = request.executionContext().callerInputs();
            JsonNode message = caller.containsKey("message") ? caller.get("message") : caller.get("task");
            if (message != null) {
                baseInput.set("message", message);
            }
            String customerMessage = request.executionContext().customerMessage();
            if (customerMessage != null) {
                // The customer's raw words, also for a delegated child whose input.message is the task.
                baseInput.put(ExecutionContext.CUSTOMER_MESSAGE_KEY, customerMessage);
            }
        }
        if (request.routing() != null && request.routing().promptInput() != null && request.routing().promptInput().isObject()) {
            request.routing().promptInput().fields().forEachRemaining(e -> baseInput.set(e.getKey(), e.getValue()));
        }
        UUID conversationId = request.conversationId();
        UUID environmentId = request.agent().environmentId();
        return new DirectToolChatModel(options, baseInput, (template, input) ->
                VariableResolver.render(template, input, loadTurnState(conversationId), loadTurnVars(environmentId),
                        loadTurnSystem(conversationId, environmentId)));
    }

    // Package-private (not private) so ApplyDescriptionOverrideTest in this same package can exercise
    // this method's descriptionOverride/paramBindings wiring directly, without standing up a full
    // AiServices instance (assemble() needs a real/mocked ChatModelFactory, KnowledgeRetrieverFactory,
    // etc. that this method's own logic doesn't touch).
    void addGrantedTools(AssemblyRequest request, Map<ToolSpecification, ToolExecutor> toolMap, JsonNode state, JsonNode vars) {
        addGrantedTools(request, toolMap, state, vars, null);
    }

    void addGrantedTools(AssemblyRequest request, Map<ToolSpecification, ToolExecutor> toolMap, JsonNode state,
                         JsonNode vars, JsonNode system) {
        List<Tool> grantedTools = request.grantedTools() == null ? List.of() : request.grantedTools();
        Set<UUID> grantedToolIds = grantedTools.stream().map(Tool::id).collect(Collectors.toUnmodifiableSet());
        Map<UUID, AssemblyRequest.GrantConstraints> grantConstraintsByToolId =
                request.grantConstraintsByToolId() == null ? Map.of() : request.grantConstraintsByToolId();
        Map<UUID, JsonNode> paramBindingsByToolId = new LinkedHashMap<>();
        grantConstraintsByToolId.forEach((toolId, constraints) -> {
            if (constraints != null && constraints.paramBindings() != null && !constraints.paramBindings().isEmpty()) {
                paramBindingsByToolId.put(toolId, constraints.paramBindings());
            }
        });
        ToolAccessContext accessContext = new ToolAccessContext(
                request.agent().id(), grantedToolIds, request.conversationId(), paramBindingsByToolId,
                request.executionContext() != null ? request.executionContext().callerInputs() : Map.of());
        for (Tool tool : grantedTools) {
            AssemblyRequest.GrantConstraints constraints = grantConstraintsByToolId.get(tool.id());
            ToolSpecification specification = toolSpecFactory.specificationFor(
                    tool, constraints != null ? constraints.paramBindings() : null, state, vars, system);
            if (constraints != null && constraints.descriptionOverride() != null
                    && !constraints.descriptionOverride().isBlank()) {
                // descriptionOverride only affects what the model SEES — the ToolSpecification shown
                // to it — never execution; rebuild with the same name/parameters, just swap description.
                // Same state/vars-only namespace answer as agent instructionsText above: a tool's own
                // input.* schema doesn't exist yet at spec-build time.
                String resolvedOverride = VariableResolver.render(constraints.descriptionOverride(), null, state, vars, system);
                specification = specification.toBuilder().description(resolvedOverride).build();
            }
            toolMap.put(specification, toolSpecFactory.executorFor(tool, accessContext));
        }
    }

    private void addBuiltinTools(AssemblyRequest request, Map<ToolSpecification, ToolExecutor> toolMap) {
        for (BuiltinToolProvider provider : builtinToolProviders.orderedStream().toList()) {
            try {
                Map<ToolSpecification, ToolExecutor> tools = provider.toolsFor(request);
                if (tools != null) {
                    toolMap.putAll(tools);
                }
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(AgentAssemblerImpl.class)
                        .warn("Built-in tool provider {} failed; skipping it this turn: {}",
                                provider.getClass().getSimpleName(), e.toString());
            }
        }
    }

    private void addDelegationTools(AssemblyRequest request, Map<ToolSpecification, ToolExecutor> toolMap,
                                    JsonNode state, JsonNode vars, Set<String> immediateReturnToolNames) {
        TurnRouting routing = request.routing();
        List<DelegatableChild> children = request.delegatableChildren();
        // A child inherits this agent's prompt layers (shared instructions / guardrails).
        ExecutionContext childBase = request.executionContext() == null ? null
                : request.executionContext().withAncestorLayer(PromptLayer.of(request.agent()));
        if (children != null) {
            for (DelegatableChild child : children) {
                // Not delegable/visible children aren't offered to the model at all; DelegatingSubagentTool
                // re-checks canDelegate at call time as defense in depth against an edge changing mid-turn.
                if (!child.edge().isVisible() || !child.edge().canDelegate()) {
                    continue;
                }
                if (child.edge().mode() == SubagentEdgeMode.TRANSFER) {
                    // Transfers only exist on a top-level hop (a delegated child can't hand the
                    // conversation over); without routing the edge simply isn't offered.
                    if (routing == null || routing.sink() == null) {
                        continue;
                    }
                    String entry = child.edge().entryCondition() == null || child.edge().entryCondition().isBlank() ? null
                            : VariableResolver.render(child.edge().entryCondition(), null, state, vars);
                    ToolSpecification spec = RoutingTools.transferSpecification(child.agent(), child.edge(), entry);
                    toolMap.put(spec, RoutingTools.transferExecutor(child.agent(), routing));
                    immediateReturnToolNames.add(spec.name());
                    continue;
                }
                DelegatingSubagentTool delegatingTool = new DelegatingSubagentTool(
                        child.agent(), child.edge(), childBase, request.subagentDelegate(),
                        toolVariablesPort, request.conversationId(), request.agent().environmentId(), traceRecorderPort);
                toolMap.put(delegatingTool.specification(), delegatingTool.executor());
            }
        }
        if (routing != null && routing.sink() != null && routing.caller() != null) {
            ToolSpecification spec = RoutingTools.returnSpecification(routing.caller());
            toolMap.put(spec, RoutingTools.returnExecutor(routing));
            immediateReturnToolNames.add(spec.name());
        }
    }

    private List<ContentRetriever> buildRetrievers(AssemblyRequest request) {
        List<KnowledgeBase> knowledgeBases = request.linkedKnowledgeBases();
        if (knowledgeBases == null || knowledgeBases.isEmpty()) {
            return List.of();
        }
        Map<UUID, EmbeddingModel> embeddingModels = request.embeddingModelsByKnowledgeBaseId();
        List<ContentRetriever> retrievers = new ArrayList<>();
        Map<UUID, ContentRetriever> prebuilt = request.knowledgeRetrieversByKnowledgeBaseId();
        for (KnowledgeBase knowledgeBase : knowledgeBases) {
            if (prebuilt != null && prebuilt.containsKey(knowledgeBase.id())) {
                retrievers.add(prebuilt.get(knowledgeBase.id()));
                continue;
            }
            EmbeddingModel embeddingModel = embeddingModels == null ? null : embeddingModels.get(knowledgeBase.id());
            if (embeddingModel == null) {
                // No resolvable embedding model for this KB — skip it rather than failing the whole
                // chat turn over one mis-wired knowledge base.
                continue;
            }
            retrievers.add(knowledgeRetrieverFactory.retrieverFor(knowledgeBase, request.dataSource(), embeddingModel));
        }
        return retrievers;
    }

    /**
     * The agent's reply checks for this assembly: the customer's raw message from the execution context
     * (never the retrieval-augmented one), the language state fallback read live, the grounding verifier
     * resolved lazily within the agent's project, and each run recorded as a {@code GUARDRAIL} trace row
     * under the invocation's {@code LLM_CALL} row.
     */
    private ReplyCheckOutputGuardrail replyChecks(AssemblyRequest request, ReplyGuardrailOptions options,
                                                  FinalCallRecorder recorder, UUID traceKey, List<String> toolNames) {
        Agent agent = request.agent();
        UUID conversationId = request.conversationId();
        ExecutionContext context = request.executionContext();
        String customerMessage = context == null ? null : context.customerMessage();
        String stateKey = options.languageMatch() == null ? null : options.languageMatch().stateKey();
        Supplier<String> stateLanguage = () -> {
            if (stateKey == null) {
                return null;
            }
            JsonNode state = loadTurnState(conversationId);
            JsonNode value = state == null ? null : state.get(stateKey);
            return value == null || value.isNull() ? null : value.asText();
        };
        UUID modelConfigId = options.grounding() == null ? null : options.grounding().modelConfigId();
        Supplier<Optional<ChatModel>> verifier = () -> {
            GuardrailVerifierModelResolver resolver = verifierModelResolver.getIfAvailable();
            return resolver == null ? Optional.empty() : resolver.resolve(agent.environmentId(), modelConfigId);
        };
        UUID parentTraceId = context == null ? null : context.rootTraceId();
        Consumer<ReplyCheckOutputGuardrail.Outcome> sink = outcome -> {
            if (traceRecorderPort == null || conversationId == null) {
                return;
            }
            ObjectMapper mapper = new ObjectMapper();
            ObjectNode input = mapper.createObjectNode();
            input.set("checks", mapper.valueToTree(outcome.checks()));
            input.put("agentSlug", agent.slug());
            traceRecorderPort.recordSpan(conversationId, agent.id(), parentTraceId,
                    TraceRecorderPort.SpanKind.GUARDRAIL, input, mapper.valueToTree(outcome.toMap()),
                    (int) outcome.latencyMs(), null, outcome.startedAt());
        };
        return new ReplyCheckOutputGuardrail(new ReplyCheckOutputGuardrail.Settings(options, customerMessage,
                stateLanguage, toolNames, verifier, recorder,
                () -> agentInvocationSpanRegistry == null ? null
                        : agentInvocationSpanRegistry.parentContextForConversation(traceKey),
                sink));
    }

    /** The model as-is, or wrapped so its requests are recorded (see {@link FinalCallRecorder}). */
    private static StreamingChatModel recordedModel(
            FinalCallRecorder recorder, StreamingChatModel model) {
        return recorder == null ? model : recorder.wrap(model);
    }
}
