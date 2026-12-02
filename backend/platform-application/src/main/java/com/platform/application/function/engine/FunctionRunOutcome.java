package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Result of {@link FunctionEngine#run}. {@code output} is null when the run failed; {@code params} is the
 * validated params with defaults applied (null when param validation itself failed).
 */
public record FunctionRunOutcome(boolean succeeded, JsonNode output, JsonNode params, List<StepTrace> steps,
                                 String error) {}
