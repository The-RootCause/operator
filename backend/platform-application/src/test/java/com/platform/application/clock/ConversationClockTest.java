package com.platform.application.clock;

import com.platform.persistence.jpa.entity.ConversationEntity;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ConversationClockTest {

    static final Instant CREATED = Instant.parse("2026-05-01T10:00:00Z");
    static final Instant OVERRIDE = Instant.parse("2030-01-02T03:04:05Z");

    /** A wall clock the test can move. */
    static final class MovableClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(CREATED);

        void advance(Duration d) {
            now.updateAndGet(i -> i.plus(d));
        }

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
            return now.get();
        }
    }

    private static ConversationEntity conversation(Instant override, boolean frozen) {
        return ConversationEntity.builder().createdAt(CREATED).clockOverride(override).clockFrozen(frozen).build();
    }

    @Test
    void pinnedClockAdvancesWithWallTimeByDefault() {
        MovableClock wall = new MovableClock();
        ConversationClock clock = new ConversationClock();
        clock.setWallClock(wall);
        ConversationEntity conversation = conversation(OVERRIDE, false);

        assertThat(clock.now(conversation)).isEqualTo(OVERRIDE);
        wall.advance(Duration.ofMinutes(90));
        assertThat(clock.now(conversation)).isEqualTo(OVERRIDE.plus(Duration.ofMinutes(90)));
        assertThat(clock.describe(conversation).mode()).isEqualTo(ConversationClock.MODE_ADVANCING);
        assertThat(clock.describe(conversation).wallNow()).isEqualTo(CREATED.plus(Duration.ofMinutes(90)));
    }

    @Test
    void frozenClockNeverMoves() {
        MovableClock wall = new MovableClock();
        ConversationClock clock = new ConversationClock();
        clock.setWallClock(wall);
        ConversationEntity conversation = conversation(OVERRIDE, true);

        wall.advance(Duration.ofDays(3));
        assertThat(clock.now(conversation)).isEqualTo(OVERRIDE);
        assertThat(clock.describe(conversation).mode()).isEqualTo(ConversationClock.MODE_FROZEN);
        assertThat(clock.describe(conversation).pinned()).isTrue();
    }

    @Test
    void frozenWithoutOverrideFreezesAtCreation() {
        MovableClock wall = new MovableClock();
        ConversationClock clock = new ConversationClock();
        clock.setWallClock(wall);
        wall.advance(Duration.ofHours(5));
        assertThat(clock.now(conversation(null, true))).isEqualTo(CREATED);
    }

    @Test
    void unpinnedConversationAndNoConversationReadTheWallClock() {
        MovableClock wall = new MovableClock();
        ConversationClock clock = new ConversationClock();
        clock.setWallClock(wall);
        wall.advance(Duration.ofSeconds(42));
        Instant expected = CREATED.plusSeconds(42);
        assertThat(clock.now(conversation(null, false))).isEqualTo(expected);
        assertThat(clock.now(null)).isEqualTo(expected);
        assertThat(clock.describe(conversation(null, false)).mode()).isEqualTo(ConversationClock.MODE_WALL);
        assertThat(clock.describe(conversation(null, false)).pinned()).isFalse();
    }

    @Test
    void wallClockBeforeCreationNeverRunsThePinnedClockBackwards() {
        assertThat(ConversationClock.compute(CREATED.minusSeconds(5), CREATED, OVERRIDE, false)).isEqualTo(OVERRIDE);
    }
}
