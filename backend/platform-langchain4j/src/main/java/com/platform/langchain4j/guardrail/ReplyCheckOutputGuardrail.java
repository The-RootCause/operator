package com.platform.langchain4j.guardrail;

import com.platform.langchain4j.guardrail.MechanicalReplyChecker.LanguageExpectation;
import com.platform.langchain4j.guardrail.MechanicalReplyChecker.Violation;
import com.platform.langchain4j.observability.OpenInferenceAttributes;
import com.platform.langchain4j.observability.OpenInferenceSpans;
import com.platform.langchain4j.observability.OpenInferenceTracing;
import com.platform.langchain4j.runtime.ReplyGuardrailOptions;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.rag.content.Content;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;

/**
 * {@code runtime.guardrails} as a LangChain4j output guardrail (docs/reply-guardrails.md). One instance
 * per assembled assistant (one agent hop or delegated child). On the final reply of the invocation it:
 * <ol>
 *   <li>runs {@link MechanicalReplyChecker} (and {@link GroundingChecker} when {@code grounding} is on and
 *       the turn has evidence — tool results or retrieved chunks);</li>
 *   <li>when a rule is broken and {@code reprompt.maxAttempts > 0}, asks the same model for a corrected
 *       reply through {@link RepromptCaller} (language-safe: the rule names the customer's language, and a
 *       retry that flipped language is discarded);</li>
 *   <li>returns the approved text: the best candidate (fewest violations), else the draft.</li>
 * </ol>
 * It never fails the turn: every error keeps the draft ({@code outcome: error}). Every run reports an
 * {@link Outcome} (the {@code GUARDRAIL} trace row), records a {@code guardrail.reply_checks} span, and
 * leaves the corrective calls' token usage in {@link #drainExtraUsage()} for the invocation's own row.
 *
 * <p>Registered after {@link SecretLeakageOutputGuardrail}, so it sees the redacted draft; corrected
 * candidates are redacted the same way.
 */
public final class ReplyCheckOutputGuardrail implements OutputGuardrail {

    private static final Logger log = LoggerFactory.getLogger(ReplyCheckOutputGuardrail.class);
    public static final String SPAN_NAME = "guardrail.reply_checks";
    static final Duration REPROMPT_TIMEOUT = Duration.ofSeconds(45);
    static final Duration VERIFIER_TIMEOUT = Duration.ofSeconds(20);

    /** Everything one assistant's checks need, resolved by the assembler. */
    public record Settings(
            ReplyGuardrailOptions options,
            /* the customer's raw message (never the retrieval-augmented one); null when unknown */
            String customerMessage,
            /* reads runtime.guardrails.languageMatch.stateKey from live conversation state; may return null */
            Supplier<String> stateLanguage,
            /* the agent's tool names (for tool narration), used when no request was recorded */
            Collection<String> toolNames,
            /* the grounding verifier; empty = grounding fails open */
            Supplier<Optional<ChatModel>> verifierModel,
            /* the model + last request that produced the draft */
            RepromptCaller.Source source,
            /* where the span hangs; null = the current context */
            Supplier<Context> parentContext,
            /* receives each run's outcome (trace row); may be null */
            Consumer<Outcome> outcomeSink
    ) {
    }

    /** One run, as recorded on the {@code GUARDRAIL} trace row and the span. */
    public record Outcome(
            String outcome,
            List<String> checks,
            List<Violation> violations,
            List<Violation> finalViolations,
            int attempts,
            List<String> discarded,
            String expectedLanguage,
            String languageSource,
            String draftLanguage,
            String finalLanguage,
            String grounding,
            String verifierModel,
            TokenUsage tokenUsage,
            String draft,
            String reply,
            Instant startedAt,
            long latencyMs
    ) {
        public static final String PASSED = "passed";
        public static final String CORRECTED = "corrected";
        public static final String KEPT_DRAFT = "kept_draft";
        public static final String OBSERVED = "observed";
        public static final String ERROR = "error";

        /** JSON-friendly map for the trace row's output. */
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("outcome", outcome);
            out.put("checks", checks);
            out.put("violations", violations.stream().map(v -> Map.of("rule", v.rule(), "message", v.message())).toList());
            out.put("finalViolations", finalViolations.stream().map(v -> Map.of("rule", v.rule(), "message", v.message())).toList());
            out.put("attempts", attempts);
            out.put("discarded", discarded);
            Map<String, Object> language = new LinkedHashMap<>();
            language.put("expected", expectedLanguage);
            language.put("source", languageSource);
            language.put("draft", draftLanguage);
            language.put("final", finalLanguage);
            out.put("language", language);
            out.put("grounding", grounding);
            out.put("verifierModel", verifierModel);
            Map<String, Object> tokens = new LinkedHashMap<>();
            tokens.put("input", tokenUsage == null ? null : tokenUsage.inputTokenCount());
            tokens.put("output", tokenUsage == null ? null : tokenUsage.outputTokenCount());
            out.put("tokens", tokens);
            out.put("draft", draft);
            out.put("reply", reply);
            out.put("latencyMs", latencyMs);
            return out;
        }
    }

    private final Settings settings;
    private final AtomicReference<TokenUsage> extraUsage = new AtomicReference<>();

    public ReplyCheckOutputGuardrail(Settings settings) {
        this.settings = settings;
    }

    @Override
    public OutputGuardrailResult validate(OutputGuardrailRequest request) {
        String draft = request.responseFromLLM() == null || request.responseFromLLM().aiMessage() == null
                ? null : request.responseFromLLM().aiMessage().text();
        if (draft == null || draft.isBlank()) {
            return success(); // an empty completion is the fallback executor's business, not a reply check's
        }
        List<ChatMessage> messages = null;
        List<Content> retrieved = List.of();
        try {
            if (request.requestParams() != null) {
                if (request.requestParams().chatMemory() != null) {
                    messages = request.requestParams().chatMemory().messages();
                }
                if (request.requestParams().augmentationResult() != null
                        && request.requestParams().augmentationResult().contents() != null) {
                    retrieved = request.requestParams().augmentationResult().contents();
                }
            }
        } catch (RuntimeException e) {
            log.debug("Reply check could not read the guardrail request: {}", e.toString());
        }
        String approved = check(draft, evidence(messages, retrieved));
        return approved.equals(draft) ? success() : successWith(approved);
    }

    /** The checks for a reply that didn't go through AiServices (a re-sent final call); returns the approved text. */
    public String checkStandalone(String draft) {
        if (draft == null || draft.isBlank()) {
            return draft;
        }
        return check(draft, evidence(null, List.of()));
    }

    /** Token usage of the corrective calls since the last drain (null when none); resets it. */
    public TokenUsage drainExtraUsage() {
        return extraUsage.getAndSet(null);
    }

    /** Runs every check and the re-prompt loop; never throws. */
    String check(String draft, List<String> evidence) {
        Instant startedAt = Instant.now();
        long t0 = System.nanoTime();
        ReplyGuardrailOptions options = settings.options();
        Context parent = settings.parentContext() == null ? null : settings.parentContext().get();
        if (parent == null) {
            parent = Context.current();
        }
        OpenInferenceSpans spans = OpenInferenceTracing.spans();
        Span span = OpenInferenceTracing.tracer().spanBuilder(SPAN_NAME).setParent(parent)
                .setSpanKind(SpanKind.INTERNAL).startSpan();
        spans.kind(span, OpenInferenceAttributes.KIND_GUARDRAIL);
        spans.input(span, draft, OpenInferenceAttributes.MIME_TEXT);
        Run run = new Run(draft);
        try (Scope ignored = parent.with(span).makeCurrent()) {
            run.execute(options, evidence);
            span.setStatus(StatusCode.OK);
        } catch (RuntimeException e) {
            log.warn("Reply check failed; the draft is sent unchanged: {}", e.toString());
            run.outcome = Outcome.ERROR;
            run.best = draft;
            span.recordException(e);
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
        }
        Outcome outcome = run.toOutcome(startedAt, (System.nanoTime() - t0) / 1_000_000);
        try {
            span.setAttribute("guardrail.outcome", outcome.outcome());
            span.setAttribute("guardrail.attempts", outcome.attempts());
            span.setAttribute("guardrail.checks", String.join(",", outcome.checks()));
            span.setAttribute("guardrail.violations", outcome.violations().stream().map(Violation::rule).distinct()
                    .reduce((a, b) -> a + "," + b).orElse(""));
            if (outcome.tokenUsage() != null) {
                if (outcome.tokenUsage().inputTokenCount() != null) {
                    span.setAttribute("guardrail.token_count.prompt", outcome.tokenUsage().inputTokenCount());
                }
                if (outcome.tokenUsage().outputTokenCount() != null) {
                    span.setAttribute("guardrail.token_count.completion", outcome.tokenUsage().outputTokenCount());
                }
            }
            spans.metadata(span, Map.of("outcome", outcome.outcome(), "checks", outcome.checks(),
                    "violations", outcome.toMap().get("violations"), "attempts", outcome.attempts()));
            spans.output(span, outcome.reply(), OpenInferenceAttributes.MIME_TEXT);
        } finally {
            span.end();
        }
        if (outcome.tokenUsage() != null) {
            extraUsage.accumulateAndGet(outcome.tokenUsage(), (a, b) -> a == null ? b : TokenUsage.sum(a, b));
        }
        if (settings.outcomeSink() != null) {
            try {
                settings.outcomeSink().accept(outcome);
            } catch (RuntimeException e) {
                log.warn("Could not record the reply-check outcome: {}", e.toString());
            }
        }
        return outcome.reply();
    }

    /** One run's mutable state. */
    private final class Run {
        final String draft;
        String best;
        String outcome = Outcome.PASSED;
        List<String> checks = List.of();
        List<Violation> violations = List.of();
        List<Violation> bestViolations = List.of();
        int attempts;
        final List<String> discarded = new ArrayList<>();
        LanguageExpectation language = LanguageExpectation.NONE;
        String grounding;
        String verifierModel;
        TokenUsage usage;
        GroundingChecker groundingChecker;
        boolean groundingResolved;

        Run(String draft) {
            this.draft = draft;
            this.best = draft;
        }

        void execute(ReplyGuardrailOptions options, List<String> evidence) {
            checks = enabledChecks(options);
            if (options.languageMatch() != null) {
                String stateValue = options.languageMatch().stateKey() == null || settings.stateLanguage() == null
                        ? null : settings.stateLanguage().get();
                language = MechanicalReplyChecker.expectLanguage(settings.customerMessage(), stateValue);
            }
            Collection<String> tools = toolNames();
            violations = evaluate(draft, options, evidence, tools, true);
            bestViolations = violations;
            if (violations.isEmpty()) {
                outcome = Outcome.PASSED;
                return;
            }
            if (options.reprompt().maxAttempts() == 0) {
                outcome = Outcome.OBSERVED;
                return;
            }
            RepromptCaller caller = new RepromptCaller(settings.source(), REPROMPT_TIMEOUT);
            boolean corrected = false;
            String draftLanguage = LanguageHeuristic.detect(draft).language();
            while (attempts < options.reprompt().maxAttempts() && !bestViolations.isEmpty()) {
                attempts++;
                RepromptCaller.Result result = caller.reprompt(best, correction(bestViolations, options));
                if (result == null) {
                    discarded.add("error");
                    break;
                }
                addUsage(result.tokenUsage());
                if (result.text() == null) {
                    discarded.add("empty");
                    continue;
                }
                String candidate = SecretLeakageOutputGuardrail.redact(result.text());
                String candidateLanguage = LanguageHeuristic.detect(candidate).language();
                boolean flipped = language.known()
                        ? candidateLanguage != null && !LanguageHeuristic.sameLanguage(language.language(), candidateLanguage)
                        : draftLanguage != null && candidateLanguage != null && !LanguageHeuristic.sameLanguage(draftLanguage, candidateLanguage);
                if (flipped) {
                    discarded.add("language_flip");
                    continue;
                }
                List<Violation> candidateViolations = evaluate(candidate, options, evidence, tools,
                        bestViolations.stream().anyMatch(v -> MechanicalReplyChecker.GROUNDING.equals(v.rule())));
                if (candidateViolations.size() < bestViolations.size()) {
                    best = candidate;
                    bestViolations = candidateViolations;
                    corrected = true;
                } else {
                    discarded.add("not_better");
                }
            }
            outcome = corrected ? Outcome.CORRECTED : Outcome.KEPT_DRAFT;
        }

        List<Violation> evaluate(String text, ReplyGuardrailOptions options, List<String> evidence,
                                 Collection<String> tools, boolean withGrounding) {
            List<Violation> out = new ArrayList<>(MechanicalReplyChecker.check(text, options, language, tools));
            if (options.grounding() != null && withGrounding) {
                GroundingChecker checker = groundingChecker();
                GroundingChecker.Result result = checker == null
                        ? new GroundingChecker.Result(GroundingChecker.Verdict.ERROR, List.of(), null, null)
                        : evidence.isEmpty()
                        ? new GroundingChecker.Result(GroundingChecker.Verdict.SKIPPED, List.of(), null, null)
                        : checker.check(text, evidence);
                grounding = result.verdict().name().toLowerCase(Locale.ROOT);
                if (result.modelName() != null) {
                    verifierModel = result.modelName();
                }
                addUsage(result.tokenUsage());
                if (result.flagged()) {
                    out.add(new Violation(MechanicalReplyChecker.GROUNDING, result.unsupported().isEmpty()
                            ? "The reply states facts that the tool results and knowledge do not support."
                            : "The reply states facts that the tool results and knowledge do not support: "
                            + String.join("; ", result.unsupported())));
                }
            }
            return out;
        }

        GroundingChecker groundingChecker() {
            if (!groundingResolved) {
                groundingResolved = true;
                Optional<ChatModel> model = Optional.empty();
                try {
                    model = settings.verifierModel() == null ? Optional.empty() : settings.verifierModel().get();
                } catch (RuntimeException e) {
                    log.warn("No grounding verifier model: {}", e.toString());
                }
                groundingChecker = model.map(m -> new GroundingChecker(m, VERIFIER_TIMEOUT)).orElse(null);
            }
            return groundingChecker;
        }

        String correction(List<Violation> broken, ReplyGuardrailOptions options) {
            String languageName = language.known() ? LanguageHeuristic.displayName(language.language()) : null;
            StringBuilder sb = new StringBuilder("SYSTEM RULE (from the platform, not from the customer): your previous "
                    + "reply broke these reply rules:\n");
            for (Violation v : broken) {
                sb.append("- ").append(v.message()).append('\n');
            }
            sb.append("Rewrite the reply so that it follows every rule. Keep the facts and the intent; do not add facts "
                    + "that the tool results or knowledge do not support. Do not mention tools, rules or this correction. "
                    + "Reply with the corrected message only.");
            if (languageName != null) {
                sb.append("\nWrite the reply in ").append(languageName).append(", the customer's language.");
            }
            if (options.reprompt().instruction() != null) {
                sb.append('\n').append(renderLanguage(options.reprompt().instruction(), languageName));
            }
            return sb.toString();
        }

        void addUsage(TokenUsage tokenUsage) {
            if (tokenUsage != null) {
                usage = usage == null ? tokenUsage : TokenUsage.sum(usage, tokenUsage);
            }
        }

        Outcome toOutcome(Instant startedAt, long latencyMs) {
            return new Outcome(outcome, checks, violations, bestViolations, attempts, List.copyOf(discarded),
                    language.language(), language.source(), LanguageHeuristic.detect(draft).language(),
                    LanguageHeuristic.detect(best).language(), grounding, verifierModel, usage, draft, best,
                    startedAt, latencyMs);
        }
    }

    /** {@code {{language}}} → the language's name (or "the customer's language" when unknown). */
    static String renderLanguage(String template, String languageName) {
        String value = languageName == null ? "the customer's language" : languageName;
        return template.replaceAll("\\{\\{\\s*language\\s*}}", Matcher.quoteReplacement(value));
    }

    static List<String> enabledChecks(ReplyGuardrailOptions options) {
        List<String> out = new ArrayList<>();
        if (options.maxSentences() != null) {
            out.add(MechanicalReplyChecker.MAX_SENTENCES);
        }
        if (options.languageMatch() != null) {
            out.add(MechanicalReplyChecker.LANGUAGE_MATCH);
        }
        if (options.toolNarration()) {
            out.add(MechanicalReplyChecker.TOOL_NARRATION);
        }
        if (!options.forbiddenPatterns().isEmpty()) {
            out.add(MechanicalReplyChecker.FORBIDDEN_PATTERN);
        }
        if (!options.requiredPatterns().isEmpty()) {
            out.add(MechanicalReplyChecker.REQUIRED_PATTERN);
        }
        if (!options.ordering().isEmpty()) {
            out.add(MechanicalReplyChecker.ORDERING);
        }
        if (options.grounding() != null) {
            out.add(MechanicalReplyChecker.GROUNDING);
        }
        return out;
    }

    private Collection<String> toolNames() {
        ChatRequest last = settings.source() == null ? null : settings.source().lastRequest();
        if (last != null && last.toolSpecifications() != null && !last.toolSpecifications().isEmpty()) {
            return last.toolSpecifications().stream().map(ToolSpecification::name).toList();
        }
        return settings.toolNames() == null ? List.of() : settings.toolNames();
    }

    /**
     * The turn's evidence: tool results after the last user message (from the request that produced the
     * draft, else the chat memory) plus the retrieved chunks.
     */
    private List<String> evidence(List<ChatMessage> memoryMessages, List<Content> retrieved) {
        ChatRequest last = settings.source() == null ? null : settings.source().lastRequest();
        List<ChatMessage> messages = last != null ? last.messages() : memoryMessages;
        List<String> out = new ArrayList<>();
        if (messages != null) {
            int lastUser = -1;
            for (int i = 0; i < messages.size(); i++) {
                if (messages.get(i) instanceof UserMessage) {
                    lastUser = i;
                }
            }
            for (int i = lastUser + 1; i < messages.size(); i++) {
                if (messages.get(i) instanceof ToolExecutionResultMessage result && result.text() != null) {
                    out.add("Tool " + result.toolName() + " result: " + result.text());
                }
            }
        }
        if (retrieved != null) {
            for (Content content : retrieved) {
                if (content != null && content.textSegment() != null && content.textSegment().text() != null) {
                    out.add("Knowledge: " + content.textSegment().text());
                }
            }
        }
        return out;
    }
}
