package com.platform.persistence.jpa.entity;

/**
 * A conversation's real, backend-tracked turn-state machine — {@code conversations.current_state}.
 * Deliberately unrelated to {@link ConversationStateEntity}/{@code conversation_state} (the
 * per-conversation {@code {{state.*}}} key-value store a JS/HTTP tool reads/writes) despite the
 * similarly-named column; see {@code V1__init.sql}'s comment on the {@code conversations} table.
 *
 * <p>No {@code COMPLETED} value: a finished turn folds back to {@link #IDLE} rather than a separate
 * terminal-success state — "nothing running, ripple off" is the same observable fact whether this
 * is the conversation's first turn or its fifth. See {@code ChatExecutionService.streamTurn}'s
 * javadoc for the exact five transition sites that write this column.
 */
public enum ConversationTurnState {

    /** No turn in flight. The conversation's resting state, including right after a turn completes. */
    IDLE,

    /** A turn is in flight, between the model call starting and any tool/delegation call. */
    RUNNING,

    /** The model is waiting on a non-delegation tool call ({@code beforeToolExecution}) to return. */
    WAITING_ON_TOOL,

    /** The model is waiting on a {@code delegate_to_*} subagent call ({@code beforeToolExecution}) to return. */
    DELEGATING,

    /** The turn ended in an unrecovered error ({@code persistTurnError}). */
    ERRORED
}
