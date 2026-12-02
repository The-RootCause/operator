package com.platform.application.connections;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestRunRegistryTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-25T10:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final TestRunRegistry registry = new TestRunRegistry(clock);
    private final UUID project = UUID.randomUUID();

    @Test
    void hash_isOrderIndependent_andIgnoresExcludedKeys() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("provider", "QDRANT");
        a.put("index", Map.of("dimensions", 3072, "collectionName", "x"));
        a.put("name", "One");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("name", "Two");
        b.put("index", Map.of("collectionName", "x", "dimensions", 3072));
        b.put("provider", "QDRANT");
        assertThat(registry.hash(a, List.of("name"))).isEqualTo(registry.hash(b, List.of("name")));
        assertThat(registry.hash(a, List.of())).isNotEqualTo(registry.hash(b, List.of()));
    }

    @Test
    void requirePassing_matchesHashProjectTypeAndTtl() {
        String run = registry.record(project, ConnectionType.RERANKER, "h1", true, Set.of());
        assertThatCode(() -> registry.requirePassing(project, ConnectionType.RERANKER, run, "h1")).doesNotThrowAnyException();
        assertThatThrownBy(() -> registry.requirePassing(project, ConnectionType.RERANKER, run, "h2"))
                .isInstanceOf(TestRequiredException.class).hasMessageContaining("changed");
        assertThatThrownBy(() -> registry.requirePassing(project, ConnectionType.VECTOR_DATABASE, run, "h1"))
                .isInstanceOf(TestRequiredException.class);
        assertThatThrownBy(() -> registry.requirePassing(project, ConnectionType.RERANKER, null, "h1"))
                .isInstanceOf(TestRequiredException.class);
        clock.now = clock.now.plus(Duration.ofMinutes(16));
        assertThatThrownBy(() -> registry.requirePassing(project, ConnectionType.RERANKER, run, "h1"))
                .isInstanceOf(TestRequiredException.class).hasMessageContaining("expired");
    }

    @Test
    void failedRun_isAcceptedOnlyWhenEveryFailedEnvironmentIsSkipped() {
        UUID staging = UUID.randomUUID();
        String run = registry.record(project, ConnectionType.VECTOR_DATABASE, "h", false, Set.of(staging));
        assertThatThrownBy(() -> registry.requirePassing(project, ConnectionType.VECTOR_DATABASE, run, "h"))
                .isInstanceOf(TestRequiredException.class);
        assertThatCode(() -> registry.requirePassing(project, ConnectionType.VECTOR_DATABASE, run, "h", List.of(staging)))
                .doesNotThrowAnyException();
    }

    @Test
    void simpleRegisterRequire() {
        String run = registry.register("LANGUAGE_MODEL", "x");
        assertThatCode(() -> registry.require(run, "x")).doesNotThrowAnyException();
        assertThatThrownBy(() -> registry.require(run, "y")).isInstanceOf(TestRequiredException.class);
    }
}
