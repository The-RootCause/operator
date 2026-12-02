package com.platform.langchain4j.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplyGuardrailOptionsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    @Test
    void parsesEveryRuleAndWritesACanonicalForm() throws Exception {
        UUID model = UUID.randomUUID();
        AgentRuntimeOptions options = AgentRuntimeOptions.parse(json("""
                {"guardrails": {"toolNarration": true, "maxSentences": 3,
                  "languageMatch": {"stateKey": "language"},
                  "forbiddenPatterns": ["as an ai"], "requiredPatterns": ["thank"],
                  "ordering": [{"notBefore": "order number", "pattern": "goodbye"}],
                  "grounding": {"modelConfigId": "%s"},
                  "reprompt": {"maxAttempts": 2, "instruction": "Answer in {{language}}."}}}""".formatted(model)));
        ReplyGuardrailOptions g = options.guardrails();
        assertTrue(options.hasReplyGuardrails());
        assertEquals(3, g.maxSentences());
        assertEquals("language", g.languageMatch().stateKey());
        assertTrue(g.toolNarration());
        assertEquals(model, g.grounding().modelConfigId());
        assertEquals(2, g.reprompt().maxAttempts());
        assertEquals("goodbye", g.ordering().get(0).pattern());
        assertEquals("{\"guardrails\":{\"forbiddenPatterns\":[\"as an ai\"],\"grounding\":{\"modelConfigId\":\"" + model
                        + "\"},\"languageMatch\":{\"stateKey\":\"language\"},\"maxSentences\":3,\"ordering\":[{\"notBefore\":"
                        + "\"order number\",\"pattern\":\"goodbye\"}],\"reprompt\":{\"instruction\":\"Answer in {{language}}.\","
                        + "\"maxAttempts\":2},\"requiredPatterns\":[\"thank\"],\"toolNarration\":true}}",
                options.toJson().toString());
        // canonical round trip
        assertEquals(options.toJson(), AgentRuntimeOptions.canonicalize(options.toJson()));
    }

    @Test
    void shortFormsAndDefaultsAreCanonicalised() throws Exception {
        JsonNode canonical = AgentRuntimeOptions.canonicalize(json("""
                {"guardrails": {"languageMatch": {}, "grounding": true, "toolNarration": false,
                                "forbiddenPatterns": [], "reprompt": {"maxAttempts": 1}}}"""));
        assertEquals("{\"guardrails\":{\"grounding\":true,\"languageMatch\":true}}", canonical.toString());
    }

    @Test
    void aBlockWithoutAnyRuleIsTheSameAsNoBlock() throws Exception {
        assertNull(AgentRuntimeOptions.canonicalize(json("{\"guardrails\": {}}")));
        assertNull(AgentRuntimeOptions.canonicalize(json("{\"guardrails\": {\"languageMatch\": false, \"reprompt\": {\"maxAttempts\": 0}}}")));
        AgentRuntimeOptions parsed = AgentRuntimeOptions.parse(json("{\"guardrails\": {\"toolNarration\": false}}"));
        assertFalse(parsed.hasReplyGuardrails());
        assertNull(parsed.guardrails());
    }

    @Test
    void absentGuardrailsLeaveOtherOptionsByteIdentical() throws Exception {
        String before = "{\"directTool\":{\"message\":\"Hi\",\"tool\":\"t\"},\"inheritGuardrails\":false}";
        assertEquals(before, AgentRuntimeOptions.canonicalize(json(before)).toString());
        assertFalse(AgentRuntimeOptions.parse(json(before)).hasReplyGuardrails());
        assertFalse(AgentRuntimeOptions.EMPTY.hasReplyGuardrails());
    }

    @Test
    void validationErrorsNameThePath() {
        assertPath("guardrails.maxSentences", "{\"guardrails\": {\"maxSentences\": 0}}");
        assertPath("guardrails.maxSentences", "{\"guardrails\": {\"maxSentences\": \"3\"}}");
        assertPath("guardrails.forbiddenPatterns[1]", "{\"guardrails\": {\"forbiddenPatterns\": [\"ok\", \"(unclosed\"]}}");
        assertPath("guardrails.requiredPatterns[0]", "{\"guardrails\": {\"requiredPatterns\": [\"\"]}}");
        assertPath("guardrails.ordering[0].notBefore", "{\"guardrails\": {\"ordering\": [{\"pattern\": \"a\"}]}}");
        assertPath("guardrails.ordering[0].extra", "{\"guardrails\": {\"ordering\": [{\"pattern\": \"a\", \"notBefore\": \"b\", \"extra\": 1}]}}");
        assertPath("guardrails.grounding.modelConfigId", "{\"guardrails\": {\"grounding\": {\"modelConfigId\": \"has space\"}}}");
        assertPath("guardrails.languageMatch.stateKey", "{\"guardrails\": {\"languageMatch\": {\"stateKey\": \"has space\"}}}");
        assertPath("guardrails.reprompt.maxAttempts", "{\"guardrails\": {\"reprompt\": {\"maxAttempts\": 3}}}");
        assertPath("guardrails.toolNarration", "{\"guardrails\": {\"toolNarration\": \"yes\"}}");
        assertPath("guardrails.unknown", "{\"guardrails\": {\"unknown\": true}}");
        assertPath("guardrails", "{\"guardrails\": []}");
        assertPath("guardrails.forbiddenPatterns",
                "{\"guardrails\": {\"forbiddenPatterns\": [" + "\"a\",".repeat(20) + "\"a\"]}}");
    }

    private static void assertPath(String path, String runtime) {
        RuntimeOptionsException e = assertThrows(RuntimeOptionsException.class, () -> AgentRuntimeOptions.parse(json(runtime)));
        assertEquals(path, e.path(), e.getMessage());
    }
}
