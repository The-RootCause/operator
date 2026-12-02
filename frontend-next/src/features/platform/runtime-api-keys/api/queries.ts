import { queryOptions } from '@tanstack/react-query';
import { getRuntimeApiKeys } from './service';

export const runtimeApiKeyKeys = {
  all: ['runtime-api-keys'] as const,
  list: (projectId: string) => [...runtimeApiKeyKeys.all, 'list', projectId] as const
};

export const runtimeApiKeysQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: runtimeApiKeyKeys.list(projectId),
    queryFn: () => getRuntimeApiKeys(projectId)
  });
