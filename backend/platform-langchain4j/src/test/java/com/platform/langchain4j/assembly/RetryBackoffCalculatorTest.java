package com.platform.langchain4j.assembly;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Unit coverage for the fallback-model-chains feature's exponential-backoff delay math. */
class RetryBackoffCalculatorTest {

    @Test
    void firstAttemptHasNoDelay() {
        assertEquals(Duration.ZERO, RetryBackoffCalculator.delayForAttempt(1, 500, 2.0));
    }

    @Test
    void zeroOrNegativeAttemptNumberHasNoDelay() {
        assertEquals(Duration.ZERO, RetryBackoffCalculator.delayForAttempt(0, 500, 2.0));
    }

    @Test
    void secondAttemptWaitsExactlyTheInitialDelay() {
        assertEquals(Duration.ofMillis(500), RetryBackoffCalculator.delayForAttempt(2, 500, 2.0));
    }

    @Test
    void delayDoublesEachSubsequentAttemptWithMultiplierTwo() {
        assertEquals(Duration.ofMillis(500), RetryBackoffCalculator.delayForAttempt(2, 500, 2.0));
        assertEquals(Duration.ofMillis(1000), RetryBackoffCalculator.delayForAttempt(3, 500, 2.0));
        assertEquals(Duration.ofMillis(2000), RetryBackoffCalculator.delayForAttempt(4, 500, 2.0));
        assertEquals(Duration.ofMillis(4000), RetryBackoffCalculator.delayForAttempt(5, 500, 2.0));
    }

    @Test
    void multiplierOfOneKeepsDelayConstant() {
        assertEquals(Duration.ofMillis(500), RetryBackoffCalculator.delayForAttempt(2, 500, 1.0));
        assertEquals(Duration.ofMillis(500), RetryBackoffCalculator.delayForAttempt(5, 500, 1.0));
    }

    @Test
    void nonIntegerMultiplierRoundsToNearestMillisecond() {
        // 300 * 1.5^1 = 450 exactly
        assertEquals(Duration.ofMillis(450), RetryBackoffCalculator.delayForAttempt(3, 300, 1.5));
    }
}
