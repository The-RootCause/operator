import { queryOptions } from '@tanstack/react-query';
import { getConflictDetail, getConflicts, getMergePreview, getMergeTargets } from './service';

export const mergeKeys = {
  all: ['merge'] as const,
  preview: (envId: string, targetEnvironmentId: string) => [...mergeKeys.all, 'preview', envId, targetEnvironmentId] as const,
  targets: (envId: string) => [...mergeKeys.all, 'targets', envId] as const,
  conflicts: (envId: string) => [...mergeKeys.all, 'conflicts', envId] as const,
  conflictDetail: (conflictId: string) => [...mergeKeys.all, 'conflict-detail', conflictId] as const
};

export const mergePreviewQueryOptions = (envId: string, targetEnvironmentId: string) =>
  queryOptions({
    queryKey: mergeKeys.preview(envId, targetEnvironmentId),
    queryFn: () => getMergePreview(envId, targetEnvironmentId),
    enabled: !!targetEnvironmentId,
    // A merge-preview failure (e.g. a non-GitHub-backed project — see
    // EnvironmentMergeQueryService's guard) is a clean 4xx, not a transient network blip. The
    // global default (3 retries, exponential backoff) would leave the tab looking stuck on a
    // skeleton for ~7s before the error state ever renders; retry once and surface it fast.
    retry: 1
  });

export const mergeTargetsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: mergeKeys.targets(envId),
    queryFn: () => getMergeTargets(envId),
    retry: 1
  });

export const conflictsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: mergeKeys.conflicts(envId),
    queryFn: () => getConflicts(envId)
  });

export const conflictDetailQueryOptions = (conflictId: string) =>
  queryOptions({
    queryKey: mergeKeys.conflictDetail(conflictId),
    queryFn: () => getConflictDetail(conflictId)
  });
