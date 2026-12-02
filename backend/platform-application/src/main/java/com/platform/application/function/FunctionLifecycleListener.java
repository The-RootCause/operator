package com.platform.application.function;

import com.platform.application.lifecycle.TranscriptLifecycleEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Turns {@link TranscriptLifecycleEvent}s into lifecycle function runs: after the publishing
 * transaction commits (or immediately when there is none), the dispatch is handed to the bounded
 * worker pool, so the lifecycle transition is never blocked or failed by functions.
 */
@Component
public class FunctionLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(FunctionLifecycleListener.class);

    private final FunctionService functionService;
    private final FunctionRunner runner;

    public FunctionLifecycleListener(FunctionService functionService, FunctionRunner runner) {
        this.functionService = functionService;
        this.runner = runner;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLifecycle(TranscriptLifecycleEvent event) {
        try {
            runner.submitTask(() -> functionService.dispatchLifecycle(event));
        } catch (Throwable t) {
            log.warn("Could not dispatch functions for {} on conversation {}", event.type(), event.conversationId(), t);
        }
    }
}
