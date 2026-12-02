package com.platform.application.sync;

import com.platform.persistence.jpa.entity.ActorType;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fire-and-forget full-tree resync of one environment ({@link EnvironmentResyncService}), audited
 * as {@code SYSTEM}. Runs after the current transaction commits (immediately when there is none),
 * on its own virtual thread, so the caller's request never waits on git API calls and a failure is
 * only logged. Callers: {@code EnvironmentService.create} (a new repo-backed environment,
 * fork or existing branch, whose branch content isn't in Postgres yet) and {@link
 * GitSyncEventHandler#onBranchFullResyncRequested} (a push whose changed files couldn't be listed).
 */
@Component
public class EnvironmentResyncTrigger {

    private static final Logger log = LoggerFactory.getLogger(EnvironmentResyncTrigger.class);

    private final EnvironmentResyncService resyncService;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public EnvironmentResyncTrigger(EnvironmentResyncService resyncService) {
        this.resyncService = resyncService;
    }

    public void requestResync(UUID environmentId, String reason) {
        Runnable submit = () -> executor.execute(() -> run(environmentId, reason));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit.run();
                }
            });
        } else {
            submit.run();
        }
    }

    private void run(UUID environmentId, String reason) {
        try {
            EnvironmentResyncService.EnvironmentResyncResult result =
                    resyncService.resync(environmentId, ActorType.SYSTEM, reason);
            log.info("Automatic resync of environment {} ({}): {} files, {} upserted, {} deleted, {} errors",
                    environmentId, reason, result.filesScanned(), result.upserted(), result.deleted(),
                    result.errors().size());
        } catch (RuntimeException e) {
            log.warn("Automatic resync of environment {} ({}) failed: {}", environmentId, reason, e.getMessage());
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
