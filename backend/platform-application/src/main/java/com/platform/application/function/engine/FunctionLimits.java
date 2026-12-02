package com.platform.application.function.engine;

import java.time.Duration;

/** Per-run bounds. */
public record FunctionLimits(int maxSteps, Duration runTimeout, int maxTranscriptChars) {

    public static FunctionLimits defaults() {
        return new FunctionLimits(50, Duration.ofMinutes(5), 100_000);
    }
}
