package com.platform.persistence.jpa.entity;

/**
 * Mirrors {@code com.platform.sync.ConflictKind}'s values. Duplicated locally (rather than
 * depended on) because platform-persistence does not depend on platform-syncintegration in the
 * wired module graph; a future mapper in platform-github-sync (which depends on both) can
 * translate between the two.
 */
public enum SyncConflictKind {
    STALE_BASE,
    GIT_MERGE_CONFLICT,
    SEMANTIC_CONFLICT,
    /**
     * A gitless (Postgres-only) environment merge stopped on an entity changed on both sides. No
     * {@code com.platform.sync.ConflictKind} counterpart: it never comes from the sync path.
     */
    GITLESS_MERGE_CONFLICT
}
