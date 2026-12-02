package com.platform.application.state;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/**
 * One row of {@code GET /api/v1/environments/{envId}/state-variables/suggestions}: either a
 * suggested declaration for an undeclared key seen ≥ min-occurrences times ({@code declared=false}),
 * or a type-mismatch warning for a declared key whose observed type disagrees with its declaration
 * ({@code declared=true, declaredTypeMismatch=true}). See {@link StateShapeInference} for the type,
 * shape and redaction rules.
 *
 * @param inferredType   canonical union, e.g. {@code integer}, {@code string|null}
 * @param suggestedType  the declaration type Declare would use; {@code null} when ambiguous
 * @param shape          merged shape for object/array keys, else {@code null}
 * @param presenceRatio  occurrences / observed non-empty state payloads in the environment, ≤ 1
 * @param sources        subset of {@code start}/{@code voiceflow}/{@code transcript}/{@code patch}
 */
public record StateShapeSuggestion(
        String key,
        String inferredType,
        String suggestedType,
        JsonNode shape,
        long occurrences,
        double presenceRatio,
        Instant firstSeen,
        Instant lastSeen,
        List<String> sources,
        List<JsonNode> examples,
        boolean redacted,
        boolean inconsistent,
        boolean declared,
        String declaredType,
        boolean declaredTypeMismatch) {
}
