package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Scrubs every value a tool execution resolved from a secret out of that execution's result — the
 * one central place that stops an upstream API which echoes its request (httpbin's
 * {@code "Authorization": "Bearer demo-orders-token-main"}, a JS tool that returns
 * {@code vars.TOKEN}, an error message that quotes a URL carrying a secret query parameter) from
 * leaking the secret into the LLM context, the {@code tool_call.end} SSE event, tool-call history,
 * the conversation timeline, or an exported trace span. All of those read the single string
 * {@code ToolExecutor.execute} returns, so redacting there (see
 * {@code assembly.SecretRedactingToolExecutor}) covers them at once; the test-run endpoint applies
 * the same redactor to its richer {@code ToolTestOutcome}.
 *
 * <p><b>What counts as a secret</b> ({@link #forToolCall}): every {@code is_secret}
 * {@code environment_variables} row of the tool's environment (whether referenced via
 * {@code {{vars.X}}}, a {@code JAVASCRIPT} tool's {@code vars.X}, or a {@code GLOBAL} binding), plus
 * the variable behind every {@code SECRET}-sourced param binding even if that row itself isn't
 * flagged {@code is_secret} — the binding author declared it secret. Values shorter than
 * {@link #MIN_SECRET_LENGTH} characters are skipped: redacting a 1–3 character string everywhere
 * would shred unrelated output while protecting nothing meaningful.
 *
 * <p><b>Forms detected</b> (all cheap substring matches, longest needle first): the raw value (so
 * partial occurrences such as {@code "Bearer <secret>"} or {@code "...?key=<secret>&..."} are
 * caught), its JSON-string-escaped form, its URL-encoded forms ({@code +} and {@code %20} spaces),
 * its standard and URL-safe base64 forms (with and without padding), and — so a secret embedded in
 * a larger base64 blob such as {@code Authorization: Basic base64(user:secret)} is still caught —
 * the stable base64 "core" of the value at each of the three possible byte alignments. Hex or other
 * encodings are not detected.
 *
 * <p>Each match is replaced by {@code [secret:<VAR_KEY>]}, which tells the model and a human
 * debugger which variable was there without revealing it.
 */
public final class SecretRedactor {

    public static final int MIN_SECRET_LENGTH = 4;
    /** Minimum length of an alignment-shifted base64 core needle (two 4-char groups = 48 bits). */
    private static final int MIN_BASE64_CORE_LENGTH = 8;

    private static final SecretRedactor NONE = new SecretRedactor(List.of());
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Needle(String text, String replacement) {
    }

    private final List<Needle> needles;

    private SecretRedactor(List<Needle> needles) {
        this.needles = needles;
    }

    public static SecretRedactor none() {
        return NONE;
    }

    /**
     * Builds a redactor from {@code label -> plaintext secret value}. {@code null}/short values are
     * ignored.
     */
    public static SecretRedactor of(Map<String, String> secretsByLabel) {
        if (secretsByLabel == null || secretsByLabel.isEmpty()) {
            return NONE;
        }
        Map<String, String> byNeedle = new LinkedHashMap<>();
        secretsByLabel.forEach((label, value) -> {
            if (value == null || value.length() < MIN_SECRET_LENGTH) {
                return;
            }
            String replacement = "[secret:" + label + "]";
            for (String variant : variantsOf(value)) {
                if (variant != null && variant.length() >= MIN_SECRET_LENGTH) {
                    byNeedle.putIfAbsent(variant, replacement);
                }
            }
        });
        if (byNeedle.isEmpty()) {
            return NONE;
        }
        List<Needle> needles = new ArrayList<>();
        byNeedle.forEach((text, replacement) -> needles.add(new Needle(text, replacement)));
        needles.sort(Comparator.comparingInt((Needle n) -> n.text().length()).reversed());
        return new SecretRedactor(List.copyOf(needles));
    }

    /**
     * The redactor for one tool execution in {@code environmentId}: all of the environment's secret
     * variables plus whatever {@code SECRET}-sourced bindings in {@code paramBindings} point at.
     */
    public static SecretRedactor forToolCall(ToolVariablesPort port, UUID environmentId, JsonNode paramBindings) {
        if (port == null || environmentId == null) {
            return NONE;
        }
        Map<String, String> secrets = new LinkedHashMap<>();
        Map<String, String> secretVars = port.loadSecretEnvironmentVariables(environmentId);
        if (secretVars != null) {
            secrets.putAll(secretVars);
        }
        JsonNode allVars = null;
        for (String paramName : ToolParamBindingResolver.secretParamNames(paramBindings)) {
            JsonNode binding = paramBindings.get(paramName);
            String varKey = binding.hasNonNull("varKey") ? binding.get("varKey").asText() : null;
            if (varKey == null || secrets.containsKey(varKey)) {
                continue;
            }
            if (allVars == null) {
                allVars = port.loadEnvironmentVariables(environmentId);
            }
            JsonNode value = allVars == null ? null : allVars.get(varKey);
            if (value != null && !value.isNull() && !value.isMissingNode()) {
                secrets.put(varKey, value.isTextual() ? value.asText() : value.toString());
            }
        }
        return of(secrets);
    }

    public boolean isEmpty() {
        return needles.isEmpty();
    }

    /** {@code text} with every secret occurrence replaced; {@code null} stays {@code null}. */
    public String redact(String text) {
        if (text == null || text.isEmpty() || needles.isEmpty()) {
            return text;
        }
        String result = text;
        for (Needle needle : needles) {
            if (result.contains(needle.text())) {
                result = result.replace(needle.text(), needle.replacement());
            }
        }
        return result;
    }

    /**
     * Deep-redacts a parsed tool output ({@code String}/{@code Map}/{@code List}/{@link JsonNode}
     * trees as produced by Jackson or the JS sandbox) — map keys included. Other values pass through.
     */
    public Object redactValue(Object value) {
        if (needles.isEmpty() || value == null) {
            return value;
        }
        if (value instanceof String s) {
            return redact(s);
        }
        if (value instanceof JsonNode node) {
            return redactJson(node);
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(k instanceof String ks ? redact(ks) : k, redactValue(v)));
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            list.forEach(v -> result.add(redactValue(v)));
            return result;
        }
        return value;
    }

    private JsonNode redactJson(JsonNode node) {
        if (node.isTextual()) {
            String redacted = redact(node.asText());
            return redacted.equals(node.asText()) ? node : JSON.getNodeFactory().textNode(redacted);
        }
        if (node.isObject()) {
            var result = JSON.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                result.set(redact(entry.getKey()), redactJson(entry.getValue()));
            }
            return result;
        }
        if (node.isArray()) {
            var result = JSON.createArrayNode();
            node.forEach(element -> result.add(redactJson(element)));
            return result;
        }
        return node;
    }

    private static List<String> variantsOf(String value) {
        List<String> variants = new ArrayList<>();
        variants.add(value);
        variants.add(jsonEscaped(value));
        String formEncoded = URLEncoder.encode(value, StandardCharsets.UTF_8);
        variants.add(formEncoded);
        variants.add(formEncoded.replace("+", "%20"));
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        String std = Base64.getEncoder().encodeToString(bytes);
        variants.add(std);
        variants.add(stripPadding(std));
        variants.add(stripPadding(Base64.getUrlEncoder().encodeToString(bytes)));
        for (int shift = 0; shift < 3; shift++) {
            String core = base64Core(bytes, shift);
            if (core != null && core.length() >= MIN_BASE64_CORE_LENGTH) {
                variants.add(core);
                variants.add(core.replace('+', '-').replace('/', '_'));
            }
        }
        return variants;
    }

    /**
     * The base64 characters that depend only on {@code bytes} when they sit at offset
     * {@code shift (mod 3)} inside some larger byte string: encode with {@code shift} placeholder
     * bytes in front, then keep only the 4-character groups whose three source bytes all belong to
     * {@code bytes}.
     */
    private static String base64Core(byte[] bytes, int shift) {
        int n = bytes.length;
        int firstGroup = shift == 0 ? 0 : 1;
        int endGroup = (shift + n) / 3; // exclusive: groups fully inside [shift, shift + n)
        if (endGroup <= firstGroup) {
            return null;
        }
        byte[] padded = new byte[shift + n];
        System.arraycopy(bytes, 0, padded, shift, n);
        String encoded = Base64.getEncoder().encodeToString(padded);
        return encoded.substring(4 * firstGroup, 4 * endGroup);
    }

    private static String stripPadding(String base64) {
        int end = base64.length();
        while (end > 0 && base64.charAt(end - 1) == '=') {
            end--;
        }
        return base64.substring(0, end);
    }

    private static String jsonEscaped(String value) {
        try {
            String quoted = JSON.writeValueAsString(value);
            return quoted.substring(1, quoted.length() - 1);
        } catch (Exception e) {
            return value;
        }
    }
}
