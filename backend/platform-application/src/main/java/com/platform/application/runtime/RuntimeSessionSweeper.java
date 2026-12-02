package com.platform.application.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Ends V4 sessions whose sliding expiry passed (end reason {@code timeout}, {@code runtime.session.end}
 * webhook) and deletes expired attachment uploads. Safe with several backend instances without an
 * external lock: {@code RuntimeSessionRepository.claimExpired} claims rows with
 * {@code FOR UPDATE SKIP LOCKED} inside one atomic {@code UPDATE ... RETURNING}, so each session is
 * ended (and its webhook sent) by exactly one instance; file cleanup deletes by id and tolerates a
 * file another instance already removed. There was no scheduling/lock pattern in the codebase before
 * this; {@code platform.runtime.session.sweeper-enabled=false} turns it off.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "platform.runtime.session.sweeper-enabled", havingValue = "true", matchIfMissing = true)
public class RuntimeSessionSweeper {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSessionSweeper.class);
    private static final int BATCH = 100;

    private final RuntimeSessionService sessions;
    private final RuntimeFileService files;

    public RuntimeSessionSweeper(RuntimeSessionService sessions, RuntimeFileService files) {
        this.sessions = sessions;
        this.files = files;
    }

    @Scheduled(fixedDelayString = "${platform.runtime.session.sweep-interval:PT1M}",
            initialDelayString = "${platform.runtime.session.sweep-interval:PT1M}")
    public void sweep() {
        try {
            int ended = 0;
            int batch;
            do {
                batch = sessions.sweepExpired(BATCH);
                ended += batch;
            } while (batch == BATCH);
            int deleted = files.deleteExpired();
            if (ended > 0 || deleted > 0) {
                log.info("Runtime sweeper: ended {} expired session(s), deleted {} expired file(s)", ended, deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Runtime session sweep failed", e);
        }
    }
}
