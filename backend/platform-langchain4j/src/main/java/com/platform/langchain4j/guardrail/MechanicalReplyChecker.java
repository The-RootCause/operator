package com.platform.langchain4j.guardrail;

import com.platform.langchain4j.runtime.ReplyGuardrailOptions;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The deterministic reply rules of {@code runtime.guardrails} (docs/reply-guardrails.md): max
 * sentences, language match, tool narration, forbidden/required patterns and the ordering rule
 * ("pattern A must not appear before pattern B"). Pure: no model, no I/O.
 */
public final class MechanicalReplyChecker {

    public static final String MAX_SENTENCES = "maxSentences";
    public static final String LANGUAGE_MATCH = "languageMatch";
    public static final String TOOL_NARRATION = "toolNarration";
    public static final String FORBIDDEN_PATTERN = "forbiddenPatterns";
    public static final String REQUIRED_PATTERN = "requiredPatterns";
    public static final String ORDERING = "ordering";
    public static final String GROUNDING = "grounding";

    /** One broken rule. */
    public record Violation(String rule, String message) {
    }

    /** What the language rule compares against: the expected language and where it came from. */
    public record LanguageExpectation(String language, String source) {
        public static final LanguageExpectation NONE = new LanguageExpectation(null, null);

        public boolean known() {
            return language != null;
        }
    }

    // Abbreviations whose dot doesn't end a sentence.
    private static final Pattern ABBREVIATION = Pattern.compile(
            "(?i)\\b(e\\.g|i\\.e|etc|vs|dr|mr|mrs|ms|nr|no|z\\.b|bzw|ca|usw|ggf|mme|sr|sra|ecc)\\.");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?…]+[\"')\\]]*(?=\\s|$)|\\R+");
    private static final Pattern HAS_LETTER = Pattern.compile("\\p{L}");

    private static final List<Pattern> NARRATION = List.of(
            // "I will now call the search tool", "Let me use the lookup function", "I'm going to query the API"
            Pattern.compile("(?i)\\b(i\\s*(?:'ll|will|am going to|'m going to|shall)|let me|i\\s+(?:am|'m)\\s+(?:now\\s+)?(?:calling|using|invoking))"
                    + "\\b[^.!?\\n]{0,40}?\\b(call|use|invoke|run|execute|trigger|query|calling|using|invoking)\\b[^.!?\\n]{0,40}?"
                    + "\\b(tool|tools|function|functions|api|endpoint)\\b"),
            // "Calling the `lookup_order` tool", "Using the search function"
            Pattern.compile("(?i)\\b(calling|invoking|using|executing)\\s+(the\\s+)?[`'\"]?[\\w-]+[`'\"]?\\s+(tool|function)\\b"),
            // A raw tool-call payload leaked into the text.
            Pattern.compile("\\{\\s*\"(name|tool|function|tool_name)\"\\s*:\\s*\""));

    private MechanicalReplyChecker() {
    }

    /**
     * The expected language: the customer's raw message when it is decidable (it beats any declared
     * default), else the declared state value, else none (the rule stays quiet).
     */
    public static LanguageExpectation expectLanguage(String customerMessage, String stateLanguage) {
        LanguageHeuristic.Detection customer = LanguageHeuristic.detect(customerMessage);
        if (customer.decided()) {
            return new LanguageExpectation(customer.language(), "customer");
        }
        String declared = LanguageHeuristic.normalize(stateLanguage);
        if (declared != null) {
            return new LanguageExpectation(declared, "state");
        }
        return LanguageExpectation.NONE;
    }

    /** Every mechanical rule of {@code options} against {@code reply}. */
    public static List<Violation> check(String reply, ReplyGuardrailOptions options, LanguageExpectation language,
                                        Collection<String> toolNames) {
        List<Violation> out = new ArrayList<>();
        String text = reply == null ? "" : reply;
        if (options.maxSentences() != null) {
            int sentences = countSentences(text);
            if (sentences > options.maxSentences()) {
                out.add(new Violation(MAX_SENTENCES, "The reply has " + sentences + " sentences; use at most "
                        + options.maxSentences() + "."));
            }
        }
        if (options.languageMatch() != null && language != null && language.known()) {
            LanguageHeuristic.Detection detected = LanguageHeuristic.detect(text);
            if (detected.decided() && !LanguageHeuristic.sameLanguage(language.language(), detected.language())) {
                out.add(new Violation(LANGUAGE_MATCH, "The reply is in " + LanguageHeuristic.displayName(detected.language())
                        + " but must be in " + LanguageHeuristic.displayName(language.language()) + "."));
            }
        }
        if (options.toolNarration()) {
            String narration = findNarration(text, toolNames);
            if (narration != null) {
                out.add(new Violation(TOOL_NARRATION, "The reply talks about tools or internal steps (\"" + narration
                        + "\"); answer the customer directly."));
            }
        }
        for (String regex : options.forbiddenPatterns()) {
            Matcher m = ReplyGuardrailOptions.compile(regex).matcher(text);
            if (m.find()) {
                out.add(new Violation(FORBIDDEN_PATTERN, "The reply contains forbidden text (\"" + clip(m.group()) + "\")."));
            }
        }
        for (String regex : options.requiredPatterns()) {
            if (!ReplyGuardrailOptions.compile(regex).matcher(text).find()) {
                out.add(new Violation(REQUIRED_PATTERN, "The reply is missing required text (pattern /" + regex + "/)."));
            }
        }
        for (ReplyGuardrailOptions.OrderingRule rule : options.ordering()) {
            Matcher a = ReplyGuardrailOptions.compile(rule.pattern()).matcher(text);
            Matcher b = ReplyGuardrailOptions.compile(rule.notBefore()).matcher(text);
            if (a.find() && b.find() && a.start() < b.start()) {
                out.add(new Violation(ORDERING, "\"" + clip(a.group()) + "\" must not come before \"" + clip(b.group()) + "\"."));
            }
        }
        return out;
    }

    /** Sentences: segments ending in . ! ? … or a line break that contain at least one letter. */
    public static int countSentences(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        String protectedText = ABBREVIATION.matcher(text).replaceAll(r -> r.group().replace(".", "\u0000"));
        int count = 0;
        int start = 0;
        Matcher m = SENTENCE_END.matcher(protectedText);
        while (m.find()) {
            if (HAS_LETTER.matcher(protectedText.substring(start, m.start())).find()) {
                count++;
            }
            start = m.end();
        }
        if (start < protectedText.length() && HAS_LETTER.matcher(protectedText.substring(start)).find()) {
            count++;
        }
        return count;
    }

    /** The narrating fragment, or null: narration phrases, raw tool-call JSON, or a tool's internal name. */
    static String findNarration(String text, Collection<String> toolNames) {
        for (Pattern pattern : NARRATION) {
            Matcher m = pattern.matcher(text);
            if (m.find()) {
                return clip(m.group());
            }
        }
        if (toolNames != null) {
            String lower = text.toLowerCase(Locale.ROOT);
            for (String name : toolNames) {
                // Only internal-looking names (snake_case / kebab-case); a plain word like "search" is ordinary prose.
                if (name == null || name.length() < 4 || !(name.contains("_") || name.contains("-"))) {
                    continue;
                }
                Matcher m = Pattern.compile("(?<![\\w-])" + Pattern.quote(name.toLowerCase(Locale.ROOT)) + "(?![\\w-])").matcher(lower);
                if (m.find()) {
                    return name;
                }
            }
        }
        return null;
    }

    private static String clip(String value) {
        return value.length() <= 60 ? value : value.substring(0, 57) + "...";
    }
}
