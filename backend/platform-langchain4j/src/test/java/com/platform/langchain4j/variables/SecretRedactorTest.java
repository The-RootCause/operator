package com.platform.langchain4j.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretRedactorTest {

    private static final String TOKEN = "demo-orders-token-main";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SecretRedactor redactor = SecretRedactor.of(Map.of("ORDERS_API_TOKEN", TOKEN));

    @Test
    void redactsEchoedAuthorizationHeader() {
        String httpbin = "{\"headers\":{\"Authorization\":\"Bearer " + TOKEN + "\",\"Host\":\"httpbin.org\"}}";

        String redacted = redactor.redact(httpbin);

        assertFalse(redacted.contains(TOKEN), redacted);
        assertTrue(redacted.contains("Bearer [secret:ORDERS_API_TOKEN]"), redacted);
        assertTrue(redacted.contains("httpbin.org"));
    }

    @Test
    void redactsValueEchoedInJsonBodyIncludingEscapedForm() throws Exception {
        String quoted = "p\"ss\\word/1";
        SecretRedactor r = SecretRedactor.of(Map.of("PW", quoted));
        String body = objectMapper.writeValueAsString(Map.of("json", Map.of("password", quoted), "data", "x"));

        String redacted = r.redact(body);

        assertFalse(redacted.contains(objectMapper.writeValueAsString(quoted).replaceAll("^\"|\"$", "")), redacted);
        assertTrue(redacted.contains("[secret:PW]"), redacted);
    }

    @Test
    void redactsUrlEncodedForms() {
        String spaced = "my secret+value&x";
        SecretRedactor r = SecretRedactor.of(Map.of("S", spaced));
        String plus = URLEncoder.encode(spaced, StandardCharsets.UTF_8);
        String pct20 = plus.replace("+", "%20");
        String echoed = "{\"url\":\"https://httpbin.org/anything?key=" + plus + "\",\"raw\":\"/a?key=" + pct20 + "\"}";

        String redacted = r.redact(echoed);

        assertFalse(redacted.contains(plus), redacted);
        assertFalse(redacted.contains(pct20), redacted);
        assertEquals(2, redacted.split("\\[secret:S]", -1).length - 1, redacted);
    }

    @Test
    void redactsBase64IncludingSecretEmbeddedInBasicAuth() {
        String b64 = Base64.getEncoder().encodeToString(TOKEN.getBytes(StandardCharsets.UTF_8));
        assertFalse(redactor.redact("token=" + b64).contains(b64));

        // Basic base64("user:<token>") — the token sits at an arbitrary byte offset inside the blob.
        for (String user : List.of("u", "us", "usr")) {
            String basic = Base64.getEncoder().encodeToString((user + ":" + TOKEN).getBytes(StandardCharsets.UTF_8));
            String redacted = redactor.redact("Authorization: Basic " + basic);
            assertTrue(redacted.contains("[secret:ORDERS_API_TOKEN]"), "offset " + user.length() + ": " + redacted);
            assertFalse(redacted.contains(basic), redacted);
        }
    }

    @Test
    void redactsValueInsideErrorMessage() {
        String message = "IOException: GET https://api.example.com/x?api_key=" + TOKEN + " -> 401";

        assertEquals("IOException: GET https://api.example.com/x?api_key=[secret:ORDERS_API_TOKEN] -> 401",
                redactor.redact(message));
    }

    @Test
    void deepRedactsParsedOutputTrees() throws Exception {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("headers", Map.of("Authorization", "Bearer " + TOKEN));
        output.put("list", List.of(TOKEN, 3));
        JsonNode node = objectMapper.readTree("{\"a\":[\"x " + TOKEN + "\"]}");

        String redactedMap = objectMapper.writeValueAsString(redactor.redactValue(output));
        String redactedNode = redactor.redactValue(node).toString();

        assertFalse(redactedMap.contains(TOKEN), redactedMap);
        assertTrue(redactedMap.contains("3"));
        assertFalse(redactedNode.contains(TOKEN), redactedNode);
    }

    @Test
    void ignoresTooShortAndNullValuesAndLeavesCleanTextUntouched() {
        Map<String, String> secrets = new LinkedHashMap<>();
        secrets.put("SHORT", "ab");
        secrets.put("NULL", null);
        SecretRedactor r = SecretRedactor.of(secrets);

        assertTrue(r.isEmpty());
        String clean = "nothing secret about ab";
        assertSame(clean, r.redact(clean));
    }

    @Test
    void forToolCallCoversSecretVarsAndSecretBindingsButNotPlainVars() throws Exception {
        UUID envId = UUID.randomUUID();
        JsonNode vars = objectMapper.readTree(
                "{\"ORDERS_API_TOKEN\":\"" + TOKEN + "\",\"REGION\":\"eu-west-1\",\"LEGACY_KEY\":\"legacy-plain-key\"}");
        ToolVariablesPort port = new ToolVariablesPort() {
            @Override
            public JsonNode loadEnvironmentVariables(UUID environmentId) {
                return vars;
            }

            @Override
            public Map<String, String> loadSecretEnvironmentVariables(UUID environmentId) {
                return Map.of("ORDERS_API_TOKEN", TOKEN);
            }

            @Override
            public JsonNode loadConversationState(UUID conversationId) {
                return objectMapper.createObjectNode();
            }

            @Override
            public void saveConversationState(UUID conversationId, Map<String, JsonNode> writes) {
            }
        };
        // LEGACY_KEY isn't flagged is_secret, but a SECRET binding declares it secret.
        JsonNode bindings = objectMapper.readTree("{\"apiKey\":{\"source\":\"SECRET\",\"varKey\":\"LEGACY_KEY\"}}");

        SecretRedactor r = SecretRedactor.forToolCall(port, envId, bindings);
        String redacted = r.redact(TOKEN + " legacy-plain-key eu-west-1");

        assertEquals("[secret:ORDERS_API_TOKEN] [secret:LEGACY_KEY] eu-west-1", redacted);
        assertTrue(SecretRedactor.forToolCall(port, null, bindings).isEmpty());
    }
}
