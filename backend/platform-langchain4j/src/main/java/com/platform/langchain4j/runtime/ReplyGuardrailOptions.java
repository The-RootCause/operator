package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * {@code runtime.guardrails}: opt-in reply checks run on an agent's final reply before it is sent
 * (docs/reply-guardrails.md). Every key is optional; an object with no rule enabled is dropped by
 * {@link #toJson()} (canonical {@code null}), so it behaves exactly like no {@code guardrails} key.
 *
 * <pre>
 * guardrails:
 *   maxSentences: 3
 *   languageMatch: true                 # or {stateKey: language}: fallback when the customer text is too short
 *   toolNarration: true
 *   forbiddenPatterns: ["as an ai"]     # regexes, case-insensitive
 *   requiredPatterns: ["thank"]
 *   ordering:                           # pattern must not appear before notBefore
 *     - {pattern: "goodbye", notBefore: "order number"}
 *   grounding: true                     # or {modelConfigId: &lt;uuid&gt;}: verifier model (default: project utility model)
 *   reprompt: {maxAttempts: 1, instruction: "Answer in {{language}}."}
 * </pre>
 */
public record ReplyGuardrailOptions(
        Integer maxSentences,
        LanguageMatch languageMatch,
        boolean toolNarration,
        List<String> forbiddenPatterns,
        List<String> requiredPatterns,
        List<OrderingRule> ordering,
        Grounding grounding,
        Reprompt reprompt
) {

    public static final int MAX_SENTENCES_LIMIT = 50;
    public static final int MAX_PATTERNS = 20;
    public static final int MAX_PATTERN_LENGTH = 300;
    public static final int MAX_REPROMPT_ATTEMPTS = 2;
    public static final int MAX_INSTRUCTION_LENGTH = 2000;
    private static final Pattern STATE_KEY = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    private static final Pattern MODEL_REF = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}$");
    private static final Set<String> KEYS = Set.of("maxSentences", "languageMatch", "toolNarration",
            "forbiddenPatterns", "requiredPatterns", "ordering", "grounding", "reprompt");

    /** {@code languageMatch}: the reply must be in the customer's language; {@code stateKey} = fallback. */
    public record LanguageMatch(String stateKey) {
    }

    /** {@code ordering[]}: {@code pattern} must not appear before {@code notBefore}. */
    public record OrderingRule(String pattern, String notBefore) {
    }

    /**
     * {@code grounding}: LLM verifier. {@code modelConfigRef} null = the project's utility model; otherwise a
     * model config reference (id, or slug where model configs have one). The API write path resolves it to
     * the config's id inside the agent's project ({@code RuntimeOptionsInput.resolveModelRefs}), so stored
     * values are ids; a reference that isn't an id at run time falls back to the utility model.
     */
    public record Grounding(String modelConfigRef) {

        /** The reference as an id, or {@code null} when unset or not a UUID. */
        public UUID modelConfigId() {
            if (modelConfigRef == null) {
                return null;
            }
            try {
                return UUID.fromString(modelConfigRef);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** {@code reprompt}: corrective attempts (0 = observe only) and an optional extra instruction template. */
    public record Reprompt(int maxAttempts, String instruction) {
        public static final Reprompt DEFAULT = new Reprompt(1, null);
    }

    public ReplyGuardrailOptions {
        forbiddenPatterns = forbiddenPatterns == null ? List.of() : List.copyOf(forbiddenPatterns);
        requiredPatterns = requiredPatterns == null ? List.of() : List.copyOf(requiredPatterns);
        ordering = ordering == null ? List.of() : List.copyOf(ordering);
        reprompt = reprompt == null ? Reprompt.DEFAULT : reprompt;
    }

    /** True when at least one rule is enabled (an empty block is equivalent to none). */
    public boolean hasChecks() {
        return maxSentences != null || languageMatch != null || toolNarration || !forbiddenPatterns.isEmpty()
                || !requiredPatterns.isEmpty() || !ordering.isEmpty() || grounding != null;
    }

    /** True when any mechanical (non-LLM) rule is enabled. */
    public boolean hasMechanicalChecks() {
        return maxSentences != null || languageMatch != null || toolNarration || !forbiddenPatterns.isEmpty()
                || !requiredPatterns.isEmpty() || !ordering.isEmpty();
    }

    static Object parse(JsonNode node, String path) {
        if (!node.isObject()) {
            throw new RuntimeOptionsException(path, "must be an object of reply checks");
        }
        DirectToolOptions.rejectUnknown(node, KEYS, path);
        Integer maxSentences = null;
        JsonNode max = node.get("maxSentences");
        if (max != null && !max.isNull()) {
            if (!max.isIntegralNumber() || max.asInt() < 1 || max.asInt() > MAX_SENTENCES_LIMIT) {
                throw new RuntimeOptionsException(path + ".maxSentences",
                        "must be a whole number from 1 to " + MAX_SENTENCES_LIMIT);
            }
            maxSentences = max.asInt();
        }
        LanguageMatch languageMatch = parseLanguageMatch(node.get("languageMatch"), path + ".languageMatch");
        boolean toolNarration = parseFlag(node.get("toolNarration"), path + ".toolNarration");
        List<String> forbidden = parsePatterns(node.get("forbiddenPatterns"), path + ".forbiddenPatterns");
        List<String> required = parsePatterns(node.get("requiredPatterns"), path + ".requiredPatterns");
        List<OrderingRule> ordering = parseOrdering(node.get("ordering"), path + ".ordering");
        Grounding grounding = parseGrounding(node.get("grounding"), path + ".grounding");
        Reprompt reprompt = parseReprompt(node.get("reprompt"), path + ".reprompt");
        return new ReplyGuardrailOptions(maxSentences, languageMatch, toolNarration, forbidden, required, ordering,
                grounding, reprompt);
    }

    /** Canonical JSON (key-sorted, defaults omitted); {@code null} when no rule is enabled. */
    JsonNode toJson() {
        if (!hasChecks()) {
            return null;
        }
        JsonNodeFactory f = JsonNodeFactory.instance;
        ObjectNode out = f.objectNode();
        if (!forbiddenPatterns.isEmpty()) {
            ArrayNode a = out.putArray("forbiddenPatterns");
            forbiddenPatterns.forEach(a::add);
        }
        if (grounding != null) {
            if (grounding.modelConfigRef() == null) {
                out.put("grounding", true);
            } else {
                out.putObject("grounding").put("modelConfigId", grounding.modelConfigRef());
            }
        }
        if (languageMatch != null) {
            if (languageMatch.stateKey() == null) {
                out.put("languageMatch", true);
            } else {
                out.putObject("languageMatch").put("stateKey", languageMatch.stateKey());
            }
        }
        if (maxSentences != null) {
            out.put("maxSentences", maxSentences);
        }
        if (!ordering.isEmpty()) {
            ArrayNode a = out.putArray("ordering");
            ordering.forEach(r -> a.addObject().put("notBefore", r.notBefore()).put("pattern", r.pattern()));
        }
        if (!reprompt.equals(Reprompt.DEFAULT)) {
            ObjectNode r = out.putObject("reprompt");
            if (reprompt.instruction() != null) {
                r.put("instruction", reprompt.instruction());
            }
            r.put("maxAttempts", reprompt.maxAttempts());
        }
        if (!requiredPatterns.isEmpty()) {
            ArrayNode a = out.putArray("requiredPatterns");
            requiredPatterns.forEach(a::add);
        }
        if (toolNarration) {
            out.put("toolNarration", true);
        }
        return out;
    }

    /** Compiles a stored pattern the way every check matches it (case-insensitive, Unicode-aware). */
    public static Pattern compile(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static boolean parseFlag(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return false;
        }
        if (!value.isBoolean()) {
            throw new RuntimeOptionsException(path, "must be true or false");
        }
        return value.booleanValue();
    }

    private static LanguageMatch parseLanguageMatch(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isBoolean()) {
            return value.booleanValue() ? new LanguageMatch(null) : null;
        }
        if (!value.isObject()) {
            throw new RuntimeOptionsException(path, "must be true/false or an object with stateKey");
        }
        DirectToolOptions.rejectUnknown(value, Set.of("stateKey"), path);
        JsonNode key = value.get("stateKey");
        if (key == null || key.isNull() || (key.isTextual() && key.asText().isBlank())) {
            return new LanguageMatch(null);
        }
        if (!key.isTextual() || !STATE_KEY.matcher(key.asText().trim()).matches()) {
            throw new RuntimeOptionsException(path + ".stateKey",
                    "must be a state key (letters, digits, '_', '.' or '-', at most 64 characters)");
        }
        return new LanguageMatch(key.asText().trim());
    }

    private static List<String> parsePatterns(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new RuntimeOptionsException(path, "must be a list of regular expressions");
        }
        if (value.size() > MAX_PATTERNS) {
            throw new RuntimeOptionsException(path, "at most " + MAX_PATTERNS + " patterns");
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < value.size(); i++) {
            out.add(parsePattern(value.get(i), path + "[" + i + "]"));
        }
        return out;
    }

    private static String parsePattern(JsonNode value, String path) {
        if (value == null || !value.isTextual() || value.asText().isEmpty()) {
            throw new RuntimeOptionsException(path, "must be a non-empty regular expression");
        }
        String regex = value.asText();
        if (regex.length() > MAX_PATTERN_LENGTH) {
            throw new RuntimeOptionsException(path, "at most " + MAX_PATTERN_LENGTH + " characters");
        }
        try {
            compile(regex);
        } catch (PatternSyntaxException e) {
            throw new RuntimeOptionsException(path, "is not a valid regular expression: " + e.getDescription());
        }
        return regex;
    }

    private static List<OrderingRule> parseOrdering(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new RuntimeOptionsException(path, "must be a list of {pattern, notBefore} rules");
        }
        if (value.size() > MAX_PATTERNS) {
            throw new RuntimeOptionsException(path, "at most " + MAX_PATTERNS + " rules");
        }
        List<OrderingRule> out = new ArrayList<>();
        for (int i = 0; i < value.size(); i++) {
            JsonNode rule = value.get(i);
            String rulePath = path + "[" + i + "]";
            if (rule == null || !rule.isObject()) {
                throw new RuntimeOptionsException(rulePath, "must be an object with pattern and notBefore");
            }
            DirectToolOptions.rejectUnknown(rule, Set.of("pattern", "notBefore"), rulePath);
            out.add(new OrderingRule(parsePattern(rule.get("pattern"), rulePath + ".pattern"),
                    parsePattern(rule.get("notBefore"), rulePath + ".notBefore")));
        }
        return out;
    }

    private static Grounding parseGrounding(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isBoolean()) {
            return value.booleanValue() ? new Grounding(null) : null;
        }
        if (!value.isObject()) {
            throw new RuntimeOptionsException(path, "must be true/false or an object with modelConfigId");
        }
        DirectToolOptions.rejectUnknown(value, Set.of("modelConfigId"), path);
        JsonNode id = value.get("modelConfigId");
        if (id == null || id.isNull() || (id.isTextual() && id.asText().isBlank())) {
            return new Grounding(null);
        }
        if (!id.isTextual() || !MODEL_REF.matcher(id.asText().trim()).matches()) {
            throw new RuntimeOptionsException(path + ".modelConfigId", "must be a model config id or slug");
        }
        return new Grounding(id.asText().trim());
    }

    private static Reprompt parseReprompt(JsonNode value, String path) {
        if (value == null || value.isNull()) {
            return Reprompt.DEFAULT;
        }
        if (!value.isObject()) {
            throw new RuntimeOptionsException(path, "must be an object with maxAttempts and/or instruction");
        }
        DirectToolOptions.rejectUnknown(value, Set.of("maxAttempts", "instruction"), path);
        int attempts = 1;
        JsonNode max = value.get("maxAttempts");
        if (max != null && !max.isNull()) {
            if (!max.isIntegralNumber() || max.asInt() < 0 || max.asInt() > MAX_REPROMPT_ATTEMPTS) {
                throw new RuntimeOptionsException(path + ".maxAttempts",
                        "must be 0 (observe only), 1 or " + MAX_REPROMPT_ATTEMPTS);
            }
            attempts = max.asInt();
        }
        String instruction = null;
        JsonNode text = value.get("instruction");
        if (text != null && !text.isNull()) {
            if (!text.isTextual()) {
                throw new RuntimeOptionsException(path + ".instruction", "must be text");
            }
            if (text.asText().length() > MAX_INSTRUCTION_LENGTH) {
                throw new RuntimeOptionsException(path + ".instruction",
                        "at most " + MAX_INSTRUCTION_LENGTH + " characters");
            }
            instruction = text.asText().isBlank() ? null : text.asText();
        }
        return new Reprompt(attempts, instruction);
    }
}
