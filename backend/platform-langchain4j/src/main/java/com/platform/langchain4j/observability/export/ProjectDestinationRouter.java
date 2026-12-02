package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.OpenInferenceAttributes;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Per-project fan-out: a span carrying {@code platform.project_id} is handed to one
 * {@link SpanProcessor} (a {@code BatchSpanProcessor} over a sanitizing OTLP exporter) per enabled
 * {@code observability_destinations} row of that project. A destination restricted to some
 * environments ({@link ObservabilityDestination#environmentIds()}) only gets spans whose
 * {@code platform.environment_id} is one of them (spans without the attribute are skipped by it).
 *
 * <p>Destination lists are cached per project for {@code ttl} and dropped immediately by
 * {@link #invalidate(UUID)} (called by the destination service after every write). Processors are
 * cached per destination id and only rebuilt when that destination's config actually changed; a
 * removed/changed destination's old processor is shut down (which flushes it). {@link #shutdown()}
 * flushes and closes all of them.
 */
public class ProjectDestinationRouter {

    private static final Logger log = LoggerFactory.getLogger(ProjectDestinationRouter.class);

    private record CachedProject(List<UUID> destinationIds, long expiresAtNanos) {
    }

    private record Active(ObservabilityDestination destination, SpanProcessor processor) {
    }

    private final Supplier<ProjectObservabilityPort> port;
    private final Function<ObservabilityDestination, SpanProcessor> processorFactory;
    private final long ttlNanos;
    private final LongSupplier nanoTime;

    private final Map<UUID, CachedProject> projects = new ConcurrentHashMap<>();
    private final Map<UUID, Active> active = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> projectByEnvironment = new ConcurrentHashMap<>();
    private volatile Boolean anyDestinations;
    private volatile long anyExpiresAtNanos;
    private volatile boolean shutdown;

    public ProjectDestinationRouter(Supplier<ProjectObservabilityPort> port,
                                    Function<ObservabilityDestination, SpanProcessor> processorFactory,
                                    Duration ttl) {
        this(port, processorFactory, ttl, System::nanoTime);
    }

    ProjectDestinationRouter(Supplier<ProjectObservabilityPort> port,
                             Function<ObservabilityDestination, SpanProcessor> processorFactory,
                             Duration ttl, LongSupplier nanoTime) {
        this.port = port;
        this.processorFactory = processorFactory;
        this.ttlNanos = (ttl == null ? Duration.ofSeconds(30) : ttl).toNanos();
        this.nanoTime = nanoTime;
    }

    /** Cheap: is there any enabled destination in any project? (cached) */
    public boolean anyDestinations() {
        if (shutdown) {
            return false;
        }
        long now = nanoTime.getAsLong();
        Boolean cached = anyDestinations;
        if (cached != null && anyExpiresAtNanos - now > 0) {
            return cached;
        }
        ProjectObservabilityPort p = port.get();
        boolean any = false;
        if (p != null) {
            try {
                any = p.anyEnabledDestinations();
            } catch (RuntimeException e) {
                log.warn("Could not check observability destinations: {}", e.toString());
            }
        }
        anyDestinations = any;
        anyExpiresAtNanos = now + ttlNanos;
        return any;
    }

    public boolean hasDestinations(UUID projectId) {
        return !destinationsFor(projectId).isEmpty();
    }

    /** Owning project of an environment (cached for the router's lifetime; environments never move). */
    public Optional<UUID> projectIdForEnvironment(UUID environmentId) {
        if (environmentId == null) {
            return Optional.empty();
        }
        UUID cached = projectByEnvironment.get(environmentId);
        if (cached != null) {
            return Optional.of(cached);
        }
        ProjectObservabilityPort p = port.get();
        if (p == null) {
            return Optional.empty();
        }
        try {
            Optional<UUID> projectId = p.projectIdForEnvironment(environmentId);
            projectId.ifPresent(id -> projectByEnvironment.put(environmentId, id));
            return projectId;
        } catch (RuntimeException e) {
            log.warn("Could not resolve project of environment {}: {}", environmentId, e.toString());
            return Optional.empty();
        }
    }

    void onStart(Context parentContext, ReadWriteSpan span, UUID projectId) {
        String environmentId = span.getAttribute(OpenInferenceAttributes.PLATFORM_ENVIRONMENT_ID_KEY);
        for (Active a : destinationsFor(projectId)) {
            if (a.destination().acceptsEnvironment(environmentId)) {
                a.processor().onStart(parentContext, span);
            }
        }
    }

    void onEnd(ReadableSpan span, UUID projectId) {
        String environmentId = span.getAttribute(OpenInferenceAttributes.PLATFORM_ENVIRONMENT_ID_KEY);
        for (Active a : destinationsFor(projectId)) {
            if (!a.destination().acceptsEnvironment(environmentId)) {
                continue;
            }
            try {
                a.processor().onEnd(span);
            } catch (RuntimeException e) {
                log.warn("Observability destination {} rejected a span: {}", a.destination().id(), e.toString());
            }
        }
    }

    /** Drop the cached destination list of {@code projectId}; the next span reloads it. */
    public void invalidate(UUID projectId) {
        if (projectId != null) {
            // Expire rather than remove: the next reload diffs against these ids so a deleted
            // destination's exporter gets shut down.
            long expired = nanoTime.getAsLong() - 1;
            projects.computeIfPresent(projectId, (id, cached) -> new CachedProject(cached.destinationIds(), expired));
        }
        anyDestinations = null;
    }

    public void invalidateAll() {
        long expired = nanoTime.getAsLong() - 1;
        projects.replaceAll((id, cached) -> new CachedProject(cached.destinationIds(), expired));
        anyDestinations = null;
    }

    private List<Active> destinationsFor(UUID projectId) {
        if (projectId == null || shutdown) {
            return List.of();
        }
        long now = nanoTime.getAsLong();
        CachedProject cached = projects.get(projectId);
        if (cached == null || cached.expiresAtNanos() - now <= 0) {
            cached = reload(projectId, now);
        }
        List<Active> result = new ArrayList<>(cached.destinationIds().size());
        for (UUID id : cached.destinationIds()) {
            Active a = active.get(id);
            if (a != null) {
                result.add(a);
            }
        }
        return result;
    }

    private synchronized CachedProject reload(UUID projectId, long now) {
        CachedProject existing = projects.get(projectId);
        if (existing != null && existing.expiresAtNanos() - now > 0) {
            return existing;
        }
        List<ObservabilityDestination> loaded = List.of();
        ProjectObservabilityPort p = port.get();
        if (p != null) {
            try {
                loaded = p.enabledDestinations(projectId);
            } catch (RuntimeException e) {
                log.warn("Could not load observability destinations of project {}: {}", projectId, e.toString());
                loaded = null;
            }
        }
        if (loaded == null) {
            // Keep whatever we had (stale beats dropping traces) and retry after the TTL.
            List<UUID> keep = existing == null ? List.of() : existing.destinationIds();
            CachedProject retry = new CachedProject(keep, now + ttlNanos);
            projects.put(projectId, retry);
            return retry;
        }
        Set<UUID> previous = existing == null ? Set.of() : new HashSet<>(existing.destinationIds());
        List<UUID> ids = new ArrayList<>();
        for (ObservabilityDestination d : loaded) {
            ids.add(d.id());
            Active current = active.get(d.id());
            if (current != null && current.destination().equals(d)) {
                continue;
            }
            if (current != null) {
                shutdownQuietly(current);
            }
            try {
                active.put(d.id(), new Active(d, processorFactory.apply(d)));
            } catch (RuntimeException e) {
                active.remove(d.id());
                log.warn("Could not build exporter for observability destination {} ({}): {}", d.id(), d.name(), e.toString());
            }
        }
        for (UUID removed : previous) {
            if (!ids.contains(removed)) {
                Active gone = active.remove(removed);
                if (gone != null) {
                    shutdownQuietly(gone);
                }
            }
        }
        CachedProject fresh = new CachedProject(List.copyOf(ids), now + ttlNanos);
        projects.put(projectId, fresh);
        return fresh;
    }

    private static void shutdownQuietly(Active a) {
        try {
            a.processor().shutdown();
        } catch (RuntimeException e) {
            log.debug("Shutting down exporter of destination {} failed: {}", a.destination().id(), e.toString());
        }
    }

    /** Number of live per-destination processors (tests / diagnostics). */
    int activeProcessorCount() {
        return active.size();
    }

    public CompletableResultCode forceFlush() {
        List<CompletableResultCode> results = new ArrayList<>();
        active.values().forEach(a -> results.add(a.processor().forceFlush()));
        return CompletableResultCode.ofAll(results);
    }

    public CompletableResultCode shutdown() {
        shutdown = true;
        List<CompletableResultCode> results = new ArrayList<>();
        active.values().forEach(a -> results.add(a.processor().shutdown()));
        active.clear();
        projects.clear();
        return CompletableResultCode.ofAll(results);
    }

    static UUID projectIdOf(ReadableSpan span) {
        String raw = span.getAttribute(OpenInferenceAttributes.PLATFORM_PROJECT_ID_KEY);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
