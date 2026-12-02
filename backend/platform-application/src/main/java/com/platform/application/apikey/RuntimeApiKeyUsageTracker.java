package com.platform.application.apikey;

import com.platform.persistence.jpa.repository.RuntimeApiKeyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Records {@code runtime_api_keys.last_used_at} when a runtime key authenticates, throttled to at
 * most one write per key per {@link #THROTTLE}. Two layers: an in-memory per-key "last written"
 * cache (skips the DB entirely on the hot path) and a conditional UPDATE
 * ({@link RuntimeApiKeyRepository#touchLastUsedAt}) that also holds across backend instances.
 *
 * <p>Never throws: usage tracking is bookkeeping, and a failed write must not fail authentication.
 */
@Component
public class RuntimeApiKeyUsageTracker {

    static final Duration THROTTLE = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(RuntimeApiKeyUsageTracker.class);

    private final RuntimeApiKeyRepository runtimeApiKeyRepository;
    private final Clock clock;
    private final Map<UUID, Instant> lastWritten = new ConcurrentHashMap<>();

    @Autowired
    public RuntimeApiKeyUsageTracker(RuntimeApiKeyRepository runtimeApiKeyRepository) {
        this(runtimeApiKeyRepository, Clock.systemUTC());
    }

    RuntimeApiKeyUsageTracker(RuntimeApiKeyRepository runtimeApiKeyRepository, Clock clock) {
        this.runtimeApiKeyRepository = runtimeApiKeyRepository;
        this.clock = clock;
    }

    /** Marks {@code keyId} as used now, unless it was already marked within the last minute. */
    public void recordUse(UUID keyId) {
        if (keyId == null) {
            return;
        }
        try {
            Instant now = clock.instant();
            Instant notBefore = now.minus(THROTTLE);
            AtomicBoolean due = new AtomicBoolean(false);
            // compute() is atomic per key, so concurrent requests on one key elect a single writer.
            lastWritten.compute(keyId, (id, previous) -> {
                if (previous != null && !previous.isBefore(notBefore)) {
                    return previous;
                }
                due.set(true);
                return now;
            });
            if (due.get()) {
                runtimeApiKeyRepository.touchLastUsedAt(keyId, now, notBefore);
            }
        } catch (RuntimeException e) {
            log.warn("Could not record last use of runtime API key {}", keyId, e);
        }
    }
}
