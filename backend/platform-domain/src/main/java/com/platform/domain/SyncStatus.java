package com.platform.domain;

/** Sync state of a git-backed row relative to the commit it was last parsed from. */
public enum SyncStatus {
    CLEAN,
    DIRTY,
    CONFLICT
}
