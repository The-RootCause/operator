package com.platform.application.clock;

import com.platform.persistence.jpa.entity.ConversationEntity;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * The single source of "now" for everything a conversation's model, tools and functions see.
 *
 * <p>Without a pin it is the wall clock. With a replay pin ({@code conversations.clock_override},
 * {@code clock_frozen}, set only at creation):
 * <ul>
 *   <li>advancing (default): {@code override + (wallNow - createdAt)} — the conversation replays
 *       "as of" the override and time still passes normally;</li>
 *   <li>frozen: always {@code override} (or {@code createdAt} when frozen without an override).</li>
 * </ul>
 * The wall clock is injectable ({@link #setWallClock}) so tests can advance time deterministically.
 */
@Component
public class ConversationClock {

    /** Clock modes as reported by {@code GET /api/v1/conversations/{id}/system-variables}. */
    public static final String MODE_WALL = "wall";
    public static final String MODE_ADVANCING = "advancing";
    public static final String MODE_FROZEN = "frozen";

    private volatile Clock wallClock = Clock.systemUTC();

    /** Replaces the wall clock (tests). */
    public void setWallClock(Clock wallClock) {
        this.wallClock = wallClock == null ? Clock.systemUTC() : wallClock;
    }

    public Instant wallNow() {
        return wallClock.instant();
    }

    /** Conversation time for {@code conversation}; the wall clock for {@code null}. */
    public Instant now(ConversationEntity conversation) {
        Instant wall = wallNow();
        if (conversation == null) {
            return wall;
        }
        return compute(wall, conversation.getCreatedAt(), conversation.getClockOverride(), conversation.isClockFrozen());
    }

    /** The pure clock rule (see class javadoc). */
    public static Instant compute(Instant wallNow, Instant createdAt, Instant override, boolean frozen) {
        if (!frozen && override == null) {
            return wallNow;
        }
        Instant base = override != null ? override : (createdAt != null ? createdAt : wallNow);
        if (frozen) {
            return base;
        }
        Duration elapsed = createdAt == null ? Duration.ZERO : Duration.between(createdAt, wallNow);
        if (elapsed.isNegative()) {
            elapsed = Duration.ZERO;
        }
        return base.plus(elapsed);
    }

    /** Snapshot of the clock for the API: {@code now} is conversation time. */
    public record ClockInfo(Instant now, Instant wallNow, String mode, boolean pinned, Instant override,
                            boolean frozen, Instant createdAt) {
    }

    public ClockInfo describe(ConversationEntity conversation) {
        Instant wall = wallNow();
        Instant override = conversation.getClockOverride();
        boolean frozen = conversation.isClockFrozen();
        boolean pinned = override != null || frozen;
        String mode = !pinned ? MODE_WALL : frozen ? MODE_FROZEN : MODE_ADVANCING;
        return new ClockInfo(compute(wall, conversation.getCreatedAt(), override, frozen), wall, mode, pinned,
                override, frozen, conversation.getCreatedAt());
    }
}
