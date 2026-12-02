package com.platform.sync;

/**
 * One subagent edge of an {@code agent.yaml}: which child agent (by slug, or its stable id for
 * hand-written legacy files) this agent may delegate/transfer to, and under what rules.
 *
 * @param childRef       child agent slug (or id)
 * @param mode           {@code DELEGATE} or {@code TRANSFER}; null = DELEGATE (and omitted from YAML)
 * @param entryCondition optional natural-language entry condition (null = none)
 * @param exitCondition  optional natural-language exit condition (null = none)
 */
public record ParsedSubagentRef(
        String childRef,
        boolean canDelegate,
        boolean canReadOutput,
        boolean isVisible,
        String mode,
        String entryCondition,
        String exitCondition
) {
}
