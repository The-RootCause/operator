package com.platform.application.traffic;

import com.platform.persistence.jpa.entity.EnvironmentTrafficSplitEntity;
import com.platform.persistence.jpa.repository.EnvironmentTrafficSplitRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies {@link TrafficSplitResolver}'s core promise: routing is a deterministic function of
 * {@code externalUserId} (same user id -> same result, every call), never a per-request coin flip.
 */
class TrafficSplitResolverTest {

    @Test
    void stableBucketIsDeterministicAcrossManyCalls() {
        String[] userIds = {"user-1", "alice@example.com", "user-42", "", "a very long external user id with spaces"};
        for (String userId : userIds) {
            int first = TrafficSplitResolver.stableBucket(userId);
            for (int i = 0; i < 1000; i++) {
                assertEquals(first, TrafficSplitResolver.stableBucket(userId),
                        "stableBucket(\"" + userId + "\") must be the same on every call");
            }
            assertTrue(first >= 0 && first < 100, "bucket must be in [0, 100)");
        }
    }

    @Test
    void resolveEnvironmentIsConsistentForTheSameUserAcrossMultipleCalls() {
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        EnvironmentTrafficSplitEntity split = EnvironmentTrafficSplitEntity.builder()
                .id(UUID.randomUUID())
                .sourceEnvironmentId(source)
                .targetEnvironmentId(target)
                .percentage(50)
                .enabled(true)
                .build();

        EnvironmentTrafficSplitRepository repository = mock(EnvironmentTrafficSplitRepository.class);
        when(repository.findBySourceEnvironmentIdAndEnabledTrueOrderByCreatedAtAscIdAsc(source)).thenReturn(List.of(split));

        TrafficSplitResolver resolver = new TrafficSplitResolver(repository);

        for (String userId : new String[] {"user-a", "user-b", "user-c", "user-d", "user-e"}) {
            UUID first = resolver.resolveEnvironment(source, userId);
            for (int i = 0; i < 50; i++) {
                assertEquals(first, resolver.resolveEnvironment(source, userId),
                        "resolveEnvironment must return the same environment for the same user id every time");
            }
        }
    }

    @Test
    void multipleEnabledRulesEachGetTheirOwnConsecutiveBucketSlice() {
        UUID source = UUID.randomUUID();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<EnvironmentTrafficSplitEntity> splits = List.of(
                EnvironmentTrafficSplitEntity.builder().id(UUID.randomUUID()).sourceEnvironmentId(source)
                        .targetEnvironmentId(a).percentage(30).enabled(true).build(),
                EnvironmentTrafficSplitEntity.builder().id(UUID.randomUUID()).sourceEnvironmentId(source)
                        .targetEnvironmentId(b).percentage(20).enabled(true).build());

        assertEquals(a, TrafficSplitResolver.pick(splits, 0, source));
        assertEquals(a, TrafficSplitResolver.pick(splits, 29, source));
        assertEquals(b, TrafficSplitResolver.pick(splits, 30, source));
        assertEquals(b, TrafficSplitResolver.pick(splits, 49, source));
        assertEquals(source, TrafficSplitResolver.pick(splits, 50, source));
        assertEquals(source, TrafficSplitResolver.pick(splits, 99, source));
    }

    @Test
    void noEnabledRuleFallsBackToSourceEnvironment() {
        UUID source = UUID.randomUUID();
        EnvironmentTrafficSplitRepository repository = mock(EnvironmentTrafficSplitRepository.class);
        when(repository.findBySourceEnvironmentIdAndEnabledTrueOrderByCreatedAtAscIdAsc(source)).thenReturn(List.of());

        TrafficSplitResolver resolver = new TrafficSplitResolver(repository);

        assertEquals(source, resolver.resolveEnvironment(source, "anyone"));
    }
}
