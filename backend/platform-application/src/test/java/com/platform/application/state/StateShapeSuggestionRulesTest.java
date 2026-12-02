package com.platform.application.state;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.platform.application.state.StateShapeObservationService.ObservationRow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Threshold, declared-key exclusion/mismatch, dismissal, presence ratio and ordering of suggestions. */
class StateShapeSuggestionRulesTest {

    private static ObservationRow row(String key, String type, long occurrences, boolean dismissed, boolean redacted) {
        List<JsonNode> examples = redacted ? List.of() : List.of(TextNode.valueOf("ex"));
        return new ObservationRow(key, type, null, occurrences, List.of("start"), examples, redacted,
                Instant.EPOCH, Instant.EPOCH, dismissed);
    }

    @Test
    void thresholdDismissalAndDeclaredKeys() {
        List<StateShapeSuggestion> result = StateShapeObservationService.buildSuggestions(List.of(
                row("plan", "string", 3, false, false),            // at threshold → suggested
                row("rare", "string", 2, false, false),            // below threshold
                row("hidden", "string", 9, true, false),           // dismissed
                row("tier", "integer", 10, false, false),          // declared NUMBER, fits → omitted
                row("customer_name", "integer|string", 1, false, false) // declared STRING, mismatch → warned
        ), Map.of("tier", "NUMBER", "customer_name", "STRING"), 10, 3);

        assertEquals(List.of("customer_name", "plan"), result.stream().map(StateShapeSuggestion::key).toList());
        StateShapeSuggestion mismatch = result.get(0);
        assertTrue(mismatch.declared());
        assertTrue(mismatch.declaredTypeMismatch());
        assertEquals("STRING", mismatch.declaredType());
        assertTrue(mismatch.inconsistent());
        assertNull(mismatch.suggestedType());

        StateShapeSuggestion plan = result.get(1);
        assertFalse(plan.declared());
        assertEquals("STRING", plan.suggestedType());
        assertEquals(0.3, plan.presenceRatio());
    }

    @Test
    void orderedByOccurrencesAndRedactedRowsCarryNoExamples() {
        List<StateShapeSuggestion> result = StateShapeObservationService.buildSuggestions(List.of(
                row("a", "string", 3, false, false),
                row("auth_token", "string", 7, false, true)), Map.of(), 5, 3);
        assertEquals(List.of("auth_token", "a"), result.stream().map(StateShapeSuggestion::key).toList());
        assertTrue(result.get(0).redacted());
        assertTrue(result.get(0).examples().isEmpty());
        assertEquals(1.0, result.get(0).presenceRatio()); // capped
    }

    @Test
    void shapeOnlyForStructuredKeys() {
        JsonNode shape = TextNode.valueOf("shape");
        List<StateShapeSuggestion> result = StateShapeObservationService.buildSuggestions(List.of(
                new ObservationRow("obj", "object|null", shape, 4, List.of(), List.of(), false, Instant.EPOCH, Instant.EPOCH, false),
                new ObservationRow("str", "string", shape, 4, List.of(), List.of(), false, Instant.EPOCH, Instant.EPOCH, false)),
                Map.of(), 4, 3);
        assertEquals(shape, result.stream().filter(s -> s.key().equals("obj")).findFirst().orElseThrow().shape());
        assertNull(result.stream().filter(s -> s.key().equals("str")).findFirst().orElseThrow().shape());
    }
}
