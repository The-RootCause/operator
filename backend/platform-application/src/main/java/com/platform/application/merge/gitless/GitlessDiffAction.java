package com.platform.application.merge.gitless;

/**
 * What a {@link GitlessEntityDiff} says should happen to the TARGET side's row for this entity.
 * There is no {@code UNCHANGED}/{@code NONE} value — {@link GitlessDiffService} simply omits an
 * entity from {@link GitlessDiffResult#entries()} when there is nothing to do, the same way a git
 * diff omits unchanged files.
 */
public enum GitlessDiffAction {
    ADDED,
    MODIFIED,
    DELETED,
    CONFLICT
}
