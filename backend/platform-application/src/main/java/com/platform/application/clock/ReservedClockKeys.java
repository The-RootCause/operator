package com.platform.application.clock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.platform.application.validation.InvalidFieldException;
import com.platform.domain.SystemVariables;

/**
 * The reserved {@code __clock_override} / {@code __clock_frozen} keys of the runtime creation APIs
 * (Voiceflow-compatible V3 {@code state.variables}, V4 session {@code variables}). They are
 * stripped from the variables before validation, so they never reach conversation state, and are
 * only honoured when the request creates the conversation. Every other state writer rejects them
 * ({@code ConversationStateService.validate}).
 */
public final class ReservedClockKeys {

    private ReservedClockKeys() {
    }

    /**
     * @param variables    the stripped copy (or the original node when nothing was reserved / not an object)
     * @param pin          the requested pin, {@code null} when not effective
     * @param present      whether any reserved key appeared at all (an existing conversation must reject it)
     * @param presentField the 400 {@code field} of the reserved key found, for that rejection
     */
    public record Extracted(JsonNode variables, ClockPin pin, boolean present, String presentField) {
    }

    /** {@code field} = the variables' request path, e.g. {@code state.variables} or {@code variables}. */
    public static Extracted extract(JsonNode variables, String field) {
        if (variables == null || !variables.isObject()) {
            return new Extracted(variables, null, false, null);
        }
        boolean hasOverride = variables.has(SystemVariables.RESERVED_CLOCK_OVERRIDE);
        boolean hasFrozen = variables.has(SystemVariables.RESERVED_CLOCK_FROZEN);
        if (!hasOverride && !hasFrozen) {
            return new Extracted(variables, null, false, null);
        }
        String overrideField = field + "." + SystemVariables.RESERVED_CLOCK_OVERRIDE;
        String frozenField = field + "." + SystemVariables.RESERVED_CLOCK_FROZEN;
        ClockPin pin = ClockPin.parse(variables.get(SystemVariables.RESERVED_CLOCK_OVERRIDE),
                variables.get(SystemVariables.RESERVED_CLOCK_FROZEN), overrideField, frozenField);
        ObjectNode stripped = ((ObjectNode) variables).deepCopy();
        stripped.remove(SystemVariables.RESERVED_STATE_KEYS);
        return new Extracted(stripped, pin, true, hasOverride ? overrideField : frozenField);
    }

    /** The 400 for a reserved clock key on a request that does not create the conversation. */
    public static InvalidFieldException notAtCreation(String field) {
        return new InvalidFieldException(field, field + " is reserved: the conversation clock can only be pinned"
                + " when the conversation is created.");
    }
}
