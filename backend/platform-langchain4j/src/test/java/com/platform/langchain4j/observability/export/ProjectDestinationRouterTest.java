package com.platform.langchain4j.observability.export;

import com.platform.langchain4j.observability.CapturingSpanExporter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Per-project routing, caching/invalidation, exporter rebuild on change, and shutdown flushing. */
class ProjectDestinationRouterTest {

    private final UUID projectA = UUID.randomUUID();
    private final UUID projectB = UUID.randomUUID();
    private final Map<UUID, List<ObservabilityDestination>> rows = new ConcurrentHashMap<>();
    private final Map<UUID, CapturingSpanExporter> sinks = new ConcurrentHashMap<>();
    private final List<CapturingSpanExporter> allSinks = new ArrayList<>();
    private final AtomicInteger loads = new AtomicInteger();

    private final ProjectObservabilityPort port = new ProjectObservabilityPort() {
        @Override
        public Optional<UUID> projectIdForEnvironment(UUID environmentId) {
            return Optional.of(projectA);
        }

        @Override
        public List<ObservabilityDestination> enabledDestinations(UUID projectId) {
            loads.incrementAndGet();
            return rows.getOrDefault(projectId, List.of());
        }

        @Override
        public boolean anyEnabledDestinations() {
            return rows.values().stream().anyMatch(l -> !l.isEmpty());
        }
    };

    private final ProjectDestinationRouter router = new ProjectDestinationRouter(() -> port, d -> {
        CapturingSpanExporter sink = new CapturingSpanExporter();
        sinks.put(d.id(), sink);
        allSinks.add(sink);
        return SimpleSpanProcessor.create(sink);
    }, Duration.ofHours(1));

    private static ObservabilityDestination dest(UUID id, UUID project, String endpoint) {
        return new ObservabilityDestination(id, project, "d", "otlp", endpoint, OtlpProtocol.HTTP_PROTOBUF,
                Map.of("Authorization", "Bearer x"), true, Map.of());
    }

    private void emit(Tracer tracer, UUID project, String name) {
        Span span = tracer.spanBuilder(name).setAttribute("platform.project_id", project.toString()).startSpan();
        tracer.spanBuilder(name + ".child").setParent(io.opentelemetry.context.Context.root().with(span)).startSpan().end();
        span.end();
    }

    @Test
    void routesEachSpanOnlyToItsProjectsDestinationsIncludingChildren() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        rows.put(projectA, List.of(dest(a1, projectA, "http://a1"), dest(a2, projectA, "http://a2")));
        rows.put(projectB, List.of(dest(b1, projectB, "http://b1")));

        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .setSampler(new PlatformSampler(false, router))
                .addSpanProcessor(new PlatformSpanProcessor(List.of(), router)).build()) {
            Tracer tracer = provider.get("t");
            emit(tracer, projectA, "a-turn");
            emit(tracer, projectB, "b-turn");
            tracer.spanBuilder("no-project").startSpan().end();
        }

        assertEquals(List.of("a-turn.child", "a-turn"), sinks.get(a1).spans.stream().map(s -> s.getName()).toList());
        assertEquals(2, sinks.get(a2).spans.size());
        assertEquals(List.of("b-turn.child", "b-turn"), sinks.get(b1).spans.stream().map(s -> s.getName()).toList());
        assertTrue(allSinks.stream().allMatch(s -> s.shutdown), "SDK shutdown flushes and closes every destination");
    }

    @Test
    void restrictedDestinationsOnlyGetSpansOfTheirEnvironments() {
        UUID all = UUID.randomUUID();
        UUID stagingOnly = UUID.randomUUID();
        UUID envMain = UUID.randomUUID();
        UUID envStaging = UUID.randomUUID();
        rows.put(projectA, List.of(dest(all, projectA, "http://all"),
                new ObservabilityDestination(stagingOnly, projectA, "s", "otlp", "http://s", OtlpProtocol.HTTP_PROTOBUF,
                        Map.of(), true, Map.of(), java.util.Set.of(envStaging))));

        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .setSampler(new PlatformSampler(false, router))
                .addSpanProcessor(new PlatformSpanProcessor(List.of(), router)).build()) {
            Tracer tracer = provider.get("t");
            for (Map.Entry<String, UUID> turn : Map.of("main-turn", envMain, "staging-turn", envStaging).entrySet()) {
                Span root = tracer.spanBuilder(turn.getKey())
                        .setAttribute("platform.project_id", projectA.toString())
                        .setAttribute("platform.environment_id", turn.getValue().toString()).startSpan();
                // Children inherit platform.environment_id from the root.
                tracer.spanBuilder(turn.getKey() + ".child").setParent(io.opentelemetry.context.Context.root().with(root))
                        .startSpan().end();
                root.end();
            }
            emit(tracer, projectA, "no-env");
        }

        assertEquals(java.util.Set.of("main-turn", "main-turn.child", "staging-turn", "staging-turn.child", "no-env", "no-env.child"),
                sinks.get(all).spans.stream().map(s -> s.getName()).collect(java.util.stream.Collectors.toSet()));
        assertEquals(java.util.Set.of("staging-turn", "staging-turn.child"),
                sinks.get(stagingOnly).spans.stream().map(s -> s.getName()).collect(java.util.stream.Collectors.toSet()),
                "a restricted destination skips other environments and spans without an environment");
    }

    @Test
    void cachesUntilInvalidatedThenRebuildsOnlyChangedDestinations() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        rows.put(projectA, List.of(dest(a1, projectA, "http://a1"), dest(a2, projectA, "http://a2")));

        assertTrue(router.hasDestinations(projectA));
        assertTrue(router.hasDestinations(projectA));
        assertEquals(1, loads.get(), "cached");
        CapturingSpanExporter firstA1 = sinks.get(a1);
        CapturingSpanExporter firstA2 = sinks.get(a2);

        // a1 endpoint changes, a2 removed
        rows.put(projectA, List.of(dest(a1, projectA, "http://a1-new")));
        router.invalidate(projectA);
        assertTrue(router.hasDestinations(projectA));
        assertEquals(2, loads.get());
        assertTrue(firstA1.shutdown, "changed destination's old exporter is shut down (flushed)");
        assertTrue(firstA2.shutdown, "removed destination's exporter is shut down");
        assertFalse(sinks.get(a1).shutdown, "rebuilt exporter is live");
        assertEquals(1, router.activeProcessorCount());

        rows.put(projectA, List.of());
        router.invalidate(projectA);
        assertFalse(router.hasDestinations(projectA));
        assertEquals(0, router.activeProcessorCount());
    }

    @Test
    void unchangedDestinationKeepsItsExporterAcrossInvalidation() {
        UUID a1 = UUID.randomUUID();
        rows.put(projectA, List.of(dest(a1, projectA, "http://a1")));
        router.hasDestinations(projectA);
        CapturingSpanExporter first = sinks.get(a1);
        router.invalidate(projectA);
        router.hasDestinations(projectA);
        assertEquals(first, sinks.get(a1));
        assertFalse(first.shutdown);
    }

    @Test
    void portFailureNeverThrowsIntoTheSpanPath() {
        ProjectDestinationRouter failing = new ProjectDestinationRouter(() -> new ProjectObservabilityPort() {
            @Override
            public Optional<UUID> projectIdForEnvironment(UUID environmentId) {
                throw new RuntimeException("db down");
            }

            @Override
            public List<ObservabilityDestination> enabledDestinations(UUID projectId) {
                throw new RuntimeException("db down");
            }

            @Override
            public boolean anyEnabledDestinations() {
                throw new RuntimeException("db down");
            }
        }, d -> SpanProcessor.composite(), Duration.ofSeconds(1));
        assertFalse(failing.anyDestinations());
        assertFalse(failing.hasDestinations(projectA));
        assertTrue(failing.projectIdForEnvironment(UUID.randomUUID()).isEmpty());
    }
}
