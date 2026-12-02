package com.platform.domain;

import java.util.List;
import java.util.Set;

/**
 * The read-only {@code system.*} variable namespace and the reserved conversation-clock state keys.
 *
 * <p>System variables are <b>computed</b>, never stored: the platform recomputes them for every
 * message (agent instructions and other prompt templates), every tool call (HTTP templates, JS
 * {@code system} global, {@code SYSTEM} param bindings) and every function run (the {@code system}
 * context field). Conversation {@code state} never contains them. All time-based values read the
 * conversation's clock, which is the wall clock unless the conversation was started with a replay
 * clock pin ({@code clockOverride}/{@code clockFrozen}).
 *
 * <p>Names (always present unless noted):
 * <ul>
 *   <li>{@value #VF_NOW}: current time, ISO-8601 with the offset of {@value #VF_TIMEZONE}
 *       (second precision), e.g. {@code 2026-03-14T09:26:53+01:00}</li>
 *   <li>{@value #VF_NOW_UTC}: the same instant in UTC, e.g. {@code 2026-03-14T08:26:53Z}</li>
 *   <li>{@value #VF_DATE}: local date {@code yyyy-MM-dd}</li>
 *   <li>{@value #VF_TIME}: local time {@code HH:mm} (24 h)</li>
 *   <li>{@value #VF_WEEKDAY}: English weekday name, e.g. {@code Saturday}</li>
 *   <li>{@value #VF_TIMEZONE}: IANA zone id used for the local values</li>
 *   <li>{@value #VF_EPOCH_MS}: epoch milliseconds (number)</li>
 *   <li>{@value #CONVERSATION_ID}: the conversation (transcript) id, {@code null} without one</li>
 *   <li>{@value #ENVIRONMENT_ID}: the environment id, {@code null} when unknown</li>
 *   <li>{@value #TURN}: number of user turns the AI has received (user messages, excluding ones relayed
 *       to a human agent) — the 1-based number of the turn in progress, 0 before the first</li>
 *   <li>{@value #LOCALE}: the user's locale when known (state key {@code locale}), else {@code null}</li>
 *   <li>{@value #CLOCK_PINNED}: {@code true} when the conversation runs on a replay clock pin</li>
 * </ul>
 */
public final class SystemVariables {

    private SystemVariables() {
    }

    /** Template / JSONata / JS namespace name. */
    public static final String NAMESPACE = "system";

    public static final String VF_NOW = "vf_now";
    public static final String VF_NOW_UTC = "vf_now_utc";
    public static final String VF_DATE = "vf_date";
    public static final String VF_TIME = "vf_time";
    public static final String VF_WEEKDAY = "vf_weekday";
    public static final String VF_TIMEZONE = "vf_timezone";
    public static final String VF_EPOCH_MS = "vf_epoch_ms";
    public static final String CONVERSATION_ID = "conversation_id";
    public static final String ENVIRONMENT_ID = "environment_id";
    public static final String TURN = "turn";
    public static final String LOCALE = "locale";
    public static final String CLOCK_PINNED = "clock_pinned";

    /** Every system variable name, in display order. */
    public static final List<String> NAMES = List.of(
            VF_NOW, VF_NOW_UTC, VF_DATE, VF_TIME, VF_WEEKDAY, VF_TIMEZONE, VF_EPOCH_MS,
            CONVERSATION_ID, ENVIRONMENT_ID, TURN, LOCALE, CLOCK_PINNED);

    /** State keys that, when they hold a valid value, feed {@value #VF_TIMEZONE} / {@value #LOCALE}. */
    public static final String STATE_TIMEZONE_KEY = "timezone";
    public static final String STATE_LOCALE_KEY = "locale";

    /**
     * Reserved state keys of the Voiceflow-compatible (V3) and V4 session-creation APIs: an ISO-8601
     * instant pinning the conversation's clock. Stripped from the variables, only valid when the
     * request creates the conversation; any other state writer gets a 400.
     */
    public static final String RESERVED_CLOCK_OVERRIDE = "__clock_override";
    /** Reserved state key: {@code true} freezes the (pinned) clock instead of letting it advance. */
    public static final String RESERVED_CLOCK_FROZEN = "__clock_frozen";

    public static final Set<String> RESERVED_STATE_KEYS = Set.of(RESERVED_CLOCK_OVERRIDE, RESERVED_CLOCK_FROZEN);

    public static boolean isReservedStateKey(String key) {
        return key != null && RESERVED_STATE_KEYS.contains(key);
    }
}
