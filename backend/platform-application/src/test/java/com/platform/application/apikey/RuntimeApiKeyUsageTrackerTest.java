package com.platform.application.apikey;

import com.platform.persistence.jpa.entity.RuntimeApiKeyEntity;
import com.platform.persistence.jpa.repository.RuntimeApiKeyRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeApiKeyUsageTrackerTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-25T10:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final RuntimeApiKeyRepository repository = mock(RuntimeApiKeyRepository.class);
    private final RuntimeApiKeyUsageTracker tracker = new RuntimeApiKeyUsageTracker(repository, clock);
    private final UUID key = UUID.randomUUID();

    @Test
    void firstUse_writesWithOneMinuteThreshold() {
        Instant t0 = clock.now;
        tracker.recordUse(key);
        verify(repository).touchLastUsedAt(key, t0, t0.minusSeconds(60));
    }

    @Test
    void secondUseWithinAMinute_doesNotWrite() {
        tracker.recordUse(key);
        clock.now = clock.now.plusSeconds(59);
        tracker.recordUse(key);
        verify(repository, times(1)).touchLastUsedAt(eq(key), any(), any());
    }

    @Test
    void useAfterAMinute_writesAgain() {
        tracker.recordUse(key);
        clock.now = clock.now.plusSeconds(61);
        Instant t1 = clock.now;
        tracker.recordUse(key);
        verify(repository).touchLastUsedAt(key, t1, t1.minusSeconds(60));
        verify(repository, times(2)).touchLastUsedAt(eq(key), any(), any());
    }

    @Test
    void throttleIsPerKey() {
        UUID other = UUID.randomUUID();
        tracker.recordUse(key);
        tracker.recordUse(other);
        verify(repository).touchLastUsedAt(eq(key), any(), any());
        verify(repository).touchLastUsedAt(eq(other), any(), any());
    }

    @Test
    void repositoryFailure_neverThrows() {
        when(repository.touchLastUsedAt(any(), any(), any())).thenThrow(new IllegalStateException("db down"));
        assertDoesNotThrow(() -> tracker.recordUse(key));
    }

    @Test
    void authenticate_recordsUseOnlyForValidKeys() {
        RuntimeApiKeyService service = new RuntimeApiKeyService(repository, tracker);
        UUID keyId = UUID.randomUUID();
        RuntimeApiKeyEntity revoked = RuntimeApiKeyEntity.builder()
                .id(UUID.randomUUID()).projectId(UUID.randomUUID()).revokedAt(Instant.EPOCH).build();
        RuntimeApiKeyEntity live = RuntimeApiKeyEntity.builder()
                .id(keyId).projectId(UUID.randomUUID()).keyPrefix("rtk_live_abc").build();
        when(repository.findByKeyHash(anyString())).thenReturn(Optional.of(revoked));
        service.authenticate("rtk_live_fake-revoked");
        verify(repository, never()).touchLastUsedAt(any(), any(), any());

        when(repository.findByKeyHash(anyString())).thenReturn(Optional.of(live));
        assertTrue(service.authenticate("rtk_live_fake-live").isPresent());
        verify(repository).touchLastUsedAt(eq(keyId), any(), any());
    }
}
