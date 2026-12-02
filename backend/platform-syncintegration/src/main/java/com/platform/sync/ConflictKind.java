package com.platform.sync;

/**
 * The two distinct, non-conflatable conflict signals the sync engine can raise: a per-entity
 * blob-sha precondition failure ({@code STALE_BASE} — "refresh, your view is out of date") versus
 * a branch-to-branch merge that can't auto-resolve, either at the git text level
 * ({@code GIT_MERGE_CONFLICT}) or detected by the semantic-diff layer over entities' stable ids
 * ({@code SEMANTIC_CONFLICT}).
 */
public enum ConflictKind {
    STALE_BASE,
    GIT_MERGE_CONFLICT,
    SEMANTIC_CONFLICT
}
