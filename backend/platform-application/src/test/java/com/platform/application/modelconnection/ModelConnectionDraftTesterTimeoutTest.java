package com.platform.application.modelconnection;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.platform.application.modelconnection.ModelConnectionDraftTester.MAX_CHECK_SECONDS;
import static com.platform.application.modelconnection.ModelConnectionDraftTester.MIN_CHECK_SECONDS;
import static com.platform.application.modelconnection.ModelConnectionDraftTester.TEST_BUDGET_SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The draft test is bounded well under the frontend proxy's limit, with honest "timed out" checks. */
class ModelConnectionDraftTesterTimeoutTest {

    private static final long S = TimeUnit.SECONDS.toNanos(1);

    @Test
    void theBudgetStaysWellUnderTheThirtySecondProxyLimit() {
        assertThat(TEST_BUDGET_SECONDS).isLessThan(30);
        assertThat(MAX_CHECK_SECONDS).isLessThanOrEqualTo(TEST_BUDGET_SECONDS);
    }

    @Test
    void checksGetTheConnectionTimeoutCappedAtTheMaximum() {
        long start = 1_000 * S;
        // KEY_ACCESS took 1 s. A 60 s connection timeout is capped at MAX_CHECK_SECONDS.
        assertThat(ModelConnectionDraftTester.checksDeadline(start, start + S, 60)).isEqualTo(start + S + MAX_CHECK_SECONDS * S);
        // A short timeout is honored as is.
        assertThat(ModelConnectionDraftTester.checksDeadline(start, start + S, 8)).isEqualTo(start + 9 * S);
    }

    @Test
    void aSlowKeyCheckEatsIntoTheBudgetButLeavesTheMinimum() {
        long start = 1_000 * S;
        // KEY_ACCESS took 10 s: the overall budget ends at start + 25 s.
        assertThat(ModelConnectionDraftTester.checksDeadline(start, start + 10 * S, 60)).isEqualTo(start + TEST_BUDGET_SECONDS * S);
        // KEY_ACCESS took 24 s: the checks still get MIN_CHECK_SECONDS.
        assertThat(ModelConnectionDraftTester.checksDeadline(start, start + 24 * S, 60))
                .isEqualTo(start + 24 * S + MIN_CHECK_SECONDS * S);
        // ...but never more than the connection's own timeout.
        assertThat(ModelConnectionDraftTester.checksDeadline(start, start + 24 * S, 2)).isEqualTo(start + 26 * S);
    }

    @Test
    void aHangingCheckTimesOutAtTheDeadlineWithItsLengthInTheMessage() {
        long now = System.nanoTime();
        var window = new ModelConnectionDraftTester.Window(now - 20 * S, now + TimeUnit.MILLISECONDS.toNanos(50));
        long started = System.nanoTime();
        assertThatThrownBy(() -> window.await(new CompletableFuture<String>())).isInstanceOf(TimeoutException.class);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(2_000);
        assertThat(window.timedOut()).isEqualTo("timed out after 20 s");
    }

    @Test
    void aFinishedCheckIsReturnedEvenPastTheDeadline() throws Exception {
        long now = System.nanoTime();
        var window = new ModelConnectionDraftTester.Window(now - 30 * S, now - S);
        assertThat(window.await(CompletableFuture.completedFuture("ok"))).isEqualTo("ok");
    }

    @Test
    void theFallbackLabelNamesTheConnectionAndTheModel() {
        assertThat(ModelConnectionDraftTester.fallbackLabel("Ollama (local)", "llama3.3", "Ollama"))
                .isEqualTo("Fallback to Ollama (local) · llama3.3 works when Ollama times out");
        assertThat(ModelConnectionDraftTester.fallbackLabel(null, "gpt-4.1", "Ollama"))
                .isEqualTo("Fallback to gpt-4.1 works when Ollama times out");
    }
}
