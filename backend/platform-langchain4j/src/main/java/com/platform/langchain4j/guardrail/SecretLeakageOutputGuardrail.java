package com.platform.langchain4j.guardrail;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailResult;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LangChain4j {@link OutputGuardrail} that redacts common credential/secret patterns from an
 * agent's final response before it leaves this process — either to the end user (top-level agent)
 * or back into a parent agent's context (a delegated subagent's output, when
 * {@code SubagentEdge.canReadOutput()} lets it flow upstream).
 *
 * <p><b>Risk this addresses</b>: unlike a typical LangChain4j app where the model only ever sees
 * content the developer wrote, agents on this platform inject arbitrary, often-untrusted text into
 * the model's context on every turn — HTTP tool responses, third-party MCP server responses, and
 * (for a subagent) a task string composed by a parent LLM. Any of these can carry a live credential
 * (an upstream API key echoed back in a debug response, a bearer token in a webhook payload, a
 * secret accidentally embedded in a tool's own error text, etc.), and the model has no innate reason
 * to withhold it when producing its final answer — {@code ToolAccessGuard}'s per-agent ACL stops
 * unauthorized *tool calls*, but does nothing about what ends up in the *text* the model then says
 * out loud. This is a last line of defense, applied uniformly to every assembled {@link
 * com.platform.langchain4j.assembly.Assistant} (agents and subagents alike) since {@code
 * AgentAssemblerImpl} is the one place all of them are built.
 *
 * <p>Deliberately redacts rather than blocks ({@link #success()}/{@code failure(...)}): a false
 * positive here (e.g. a documentation snippet that merely looks like a key) should degrade to a
 * masked placeholder, not fail the whole turn — this is defense in depth, not the primary control,
 * so availability is weighted over strictness. Only high-signal, low-false-positive patterns are
 * matched (provider-prefixed API key formats, PEM private key blocks, JWTs, generic {@code
 * Authorization: Bearer} tokens) — no generic "looks like a 32-char hex string" heuristics, which
 * would false-positive constantly on legitimate ids/hashes in normal agent output.
 *
 * <p>Registered via {@code AiServices.builder(...).outputGuardrails(...)} in {@code
 * AgentAssemblerImpl}, which — per docs.langchain4j.dev/tutorials/guardrails — runs it against the
 * complete, buffered response even for a streaming {@code TokenStream}-returning {@link
 * com.platform.langchain4j.assembly.Assistant}: partial tokens are held back and only replayed to
 * the caller once the guardrail chain has approved (and possibly rewritten) the final text.
 */
public class SecretLeakageOutputGuardrail implements OutputGuardrail {

    private static final String REDACTED = "[REDACTED]";

    private static final List<Pattern> SECRET_PATTERNS = List.of(
            // OpenAI-style keys (sk-..., sk-proj-...)
            Pattern.compile("\\bsk-(?:proj-)?[A-Za-z0-9_-]{20,}\\b"),
            // Anthropic-style keys
            Pattern.compile("\\bsk-ant-[A-Za-z0-9_-]{20,}\\b"),
            // AWS access key IDs
            Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"),
            // Google API keys
            Pattern.compile("\\bAIza[0-9A-Za-z_-]{35}\\b"),
            // GitHub tokens (ghp_, gho_, ghu_, ghs_, ghr_)
            Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{36,}\\b"),
            // Slack tokens
            Pattern.compile("\\bxox[baprs]-[A-Za-z0-9-]{10,}\\b"),
            // Authorization: Bearer <token> headers echoed back verbatim
            Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._-]{20,}"),
            // PEM private key blocks
            Pattern.compile("(?s)-----BEGIN (?:RSA |EC |DSA |OPENSSH |)PRIVATE KEY-----.*?-----END (?:RSA |EC |DSA |OPENSSH |)PRIVATE KEY-----"),
            // JWTs (three dot-separated base64url segments)
            Pattern.compile("\\bey[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b"));

    @Override
    public OutputGuardrailResult validate(AiMessage responseFromLLM) {
        String text = responseFromLLM.text();
        // A null text never gets here: LangChain4j 1.20.0's guardrail executor can't handle one, so
        // AgentAssemblerImpl's model is wrapped by NullTextCompletions (null → "").
        if (text == null || text.isEmpty()) {
            return success();
        }
        String redacted = redact(text);
        return redacted.equals(text) ? success() : successWith(redacted);
    }

    /** The same redaction the guardrail applies, for text that bypasses AiServices (a re-sent final call). */
    public static String redact(String text) {
        String result = text;
        for (Pattern pattern : SECRET_PATTERNS) {
            Matcher matcher = pattern.matcher(result);
            if (matcher.find()) {
                result = matcher.replaceAll(Matcher.quoteReplacement(REDACTED));
            }
        }
        return result;
    }
}
