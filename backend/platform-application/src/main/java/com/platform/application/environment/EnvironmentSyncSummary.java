package com.platform.application.environment;

import java.util.UUID;

/**
 * Aggregate git-sync counts across every git-backed resource type in an environment (currently
 * agents, tools, knowledge bases, functions — see {@link EnvironmentService#getSyncSummary}). Backs the "Live" column on the project overview page's environments table: what
 * fraction of an environment's git-backed definitions are {@code CLEAN} (published/live) versus
 * {@code DIRTY} (drafted/uncommitted) or {@code CONFLICT}.
 */
public record EnvironmentSyncSummary(UUID environmentId, long clean, long dirty, long conflict, long total) {
}
