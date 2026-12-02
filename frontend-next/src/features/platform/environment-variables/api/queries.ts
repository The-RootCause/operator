import { queryOptions } from '@tanstack/react-query';
import { getEnvironmentVariables } from './service';

export const environmentVariableKeys = {
  all: ['environment-variables'] as const,
  list: (envId: string) => [...environmentVariableKeys.all, 'list', envId] as const
};

export const environmentVariablesQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: environmentVariableKeys.list(envId),
    queryFn: () => getEnvironmentVariables(envId)
  });
