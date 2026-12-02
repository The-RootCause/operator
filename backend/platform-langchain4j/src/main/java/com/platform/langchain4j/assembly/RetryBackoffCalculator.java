package com.platform.langchain4j.assembly;

import java.time.Duration;

/**
 * Pure exponential-backoff delay math for the fallback-model-chains retry engine — see
 * {@code platform-application}'s {@code ModelFallbackRetryExecutor} for where this is actually
 * used to schedule a delayed retry. Kept here (not in {@code platform-application}) purely so it's
 * unit-testable without any Spring/reactor wiring; it doesn't touch {@code Duration}-scheduling
 * machinery itself, just computes how long the delay should be.
 *
 * <p>Attempt numbers are 1-based: attempt 1 is the very first try (no delay before it). The delay
 * <em>before</em> attempt {@code N} (N &gt;= 2) is {@code initialDelayMs * backoffMultiplier^(N-2)}
 * — i.e. attempt 2 waits exactly {@code initialDelayMs}, attempt 3 waits
 * {@code initialDelayMs * backoffMultiplier}, attempt 4 waits
 * {@code initialDelayMs * backoffMultiplier^2}, and so on.
 */
public final class RetryBackoffCalculator {

    private RetryBackoffCalculator() {
    }

    /**
     * @param nextAttemptNumber the 1-based attempt number about to be made (must be &gt;= 1).
     * @param initialDelayMs    delay before the 2nd attempt.
     * @param backoffMultiplier multiplier applied per subsequent attempt (e.g. {@code 2.0} doubles
     *                          the delay each time).
     * @return {@link Duration#ZERO} for {@code nextAttemptNumber <= 1} (no delay before the first
     *         attempt), otherwise the computed exponential-backoff delay.
     */
    public static Duration delayForAttempt(int nextAttemptNumber, long initialDelayMs, double backoffMultiplier) {
        if (nextAttemptNumber <= 1) {
            return Duration.ZERO;
        }
        double delayMs = initialDelayMs * Math.pow(backoffMultiplier, nextAttemptNumber - 2);
        return Duration.ofMillis(Math.round(delayMs));
    }
}
