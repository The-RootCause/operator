package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.variables.SecretRedactor;
import com.platform.langchain4j.variables.ToolVariablesPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Environment id → {@link SecretRedactor} over that environment's secret variables, cached for a
 * short TTL. Called on the exporter thread for every exported span (see
 * {@link SanitizingSpanExporter}), so a secret value can never leave the process in any span
 * attribute, event attribute or status message — regardless of which listener recorded it.
 */
public class SecretRedactorLookup {

    private static final Logger log = LoggerFactory.getLogger(SecretRedactorLookup.class);

    private record Cached(SecretRedactor redactor, long expiresAtNanos) {
    }

    private final Supplier<ToolVariablesPort> port;
    private final long ttlNanos;
    private final LongSupplier nanoTime;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

    public SecretRedactorLookup(Supplier<ToolVariablesPort> port, Duration ttl) {
        this(port, ttl, System::nanoTime);
    }

    SecretRedactorLookup(Supplier<ToolVariablesPort> port, Duration ttl, LongSupplier nanoTime) {
        this.port = port;
        this.ttlNanos = (ttl == null ? Duration.ofSeconds(30) : ttl).toNanos();
        this.nanoTime = nanoTime;
    }

    public static SecretRedactorLookup none() {
        return new SecretRedactorLookup(() -> null, Duration.ZERO);
    }

    public SecretRedactor forEnvironment(UUID environmentId) {
        if (environmentId == null) {
            return SecretRedactor.none();
        }
        long now = nanoTime.getAsLong();
        Cached cached = cache.get(environmentId);
        if (cached != null && cached.expiresAtNanos() - now > 0) {
            return cached.redactor();
        }
        SecretRedactor redactor = load(environmentId);
        cache.put(environmentId, new Cached(redactor, now + ttlNanos));
        return redactor;
    }

    public void invalidate(UUID environmentId) {
        if (environmentId != null) {
            cache.remove(environmentId);
        }
    }

    private SecretRedactor load(UUID environmentId) {
        ToolVariablesPort p = port.get();
        if (p == null) {
            return SecretRedactor.none();
        }
        try {
            return SecretRedactor.of(p.loadSecretEnvironmentVariables(environmentId));
        } catch (RuntimeException e) {
            // Fail closed on content: the caller drops content attributes when this throws.
            log.warn("Could not load secret variables of environment {} for span redaction: {}", environmentId, e.toString());
            throw e;
        }
    }
}
