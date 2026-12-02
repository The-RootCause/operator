package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/** One executed step. {@code usage} is null for non-llm steps (and for llm steps whose provider reported no counts). */
public record StepTrace(String stepId, String type, StepStatus status, Instant startedAt, Instant finishedAt,
                        long durationMs, JsonNode input, JsonNode output, String error, StepUsage usage) {}
