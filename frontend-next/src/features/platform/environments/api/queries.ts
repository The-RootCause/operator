import { queryOptions } from '@tanstack/react-query';
import { getEnvironment, getEnvironments, getEnvironmentSyncSummary } from './service';

export const environmentKeys = {
  all: ['environments'] as const,
  list: (projectId: string) => [...environmentKeys.all, 'list', projectId] as const,
  detail: (envId: string) => [...environmentKeys.all, 'detail', envId] as const,
  syncSummary: (envId: string) => [...environmentKeys.all, 'sync-summary', envId] as const
};

export const environmentsQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: environmentKeys.list(projectId),
    queryFn: () => getEnvironments(projectId)
  });

export const environmentQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: environmentKeys.detail(envId),
    queryFn: () => getEnvironment(envId)
  });

export const environmentSyncSummaryQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: environmentKeys.syncSummary(envId),
    queryFn: () => getEnvironmentSyncSummary(envId)
  });
