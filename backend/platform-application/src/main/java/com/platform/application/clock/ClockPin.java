package com.platform.application.clock;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.validation.InvalidFieldException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * A replay clock pin requested at conversation creation.
 *
 * @param override the instant the conversation clock reads at creation; {@code null} = the creation
 *                 wall time (only meaningful together with {@code frozen = true})
 * @param frozen   {@code true} = the clock never advances; {@code false} = it advances with wall time
 */
public record ClockPin(Instant override, boolean frozen) {

    /** Whether this pin changes anything (an un-frozen pin without override is the wall clock). */
    public boolean isEffective() {
        return override != null || frozen;
    }

    /**
     * Parses the native start API fields. {@code overrideNode}: absent/null or an ISO-8601 instant
     * string ({@code 2026-03-14T09:26:53Z} or with an offset); {@code frozenNode}: absent/null or a
     * boolean. Returns {@code null} when nothing effective was requested.
     *
     * @throws InvalidFieldException 400 with {@code overrideField}/{@code frozenField}
     */
    public static ClockPin parse(JsonNode overrideNode, JsonNode frozenNode, String overrideField, String frozenField) {
        Instant override = null;
        if (overrideNode != null && !overrideNode.isNull() && !overrideNode.isMissingNode()) {
            if (!overrideNode.isTextual()) {
                throw new InvalidFieldException(overrideField,
                        overrideField + " must be an ISO-8601 instant string, e.g. 2026-03-14T09:26:53Z.");
            }
            override = parseInstant(overrideNode.textValue(), overrideField);
        }
        boolean frozen = false;
        if (frozenNode != null && !frozenNode.isNull() && !frozenNode.isMissingNode()) {
            if (!frozenNode.isBoolean()) {
                throw new InvalidFieldException(frozenField, frozenField + " must be a boolean.");
            }
            frozen = frozenNode.booleanValue();
        }
        ClockPin pin = new ClockPin(override, frozen);
        return pin.isEffective() ? pin : null;
    }

    static Instant parseInstant(String text, String field) {
        String trimmed = text == null ? "" : text.trim();
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(trimmed).toInstant();
            } catch (DateTimeParseException e2) {
                throw new InvalidFieldException(field,
                        field + " must be an ISO-8601 instant, e.g. 2026-03-14T09:26:53Z (got '" + text + "').");
            }
        }
    }
}
