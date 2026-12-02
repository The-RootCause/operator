import { queryOptions } from '@tanstack/react-query';
import { getGithubAppConfig } from './service';

export const githubAppConfigKeys = {
  all: ['github-app-config'] as const,
  detail: (orgId: string) => [...githubAppConfigKeys.all, 'detail', orgId] as const
};

export const githubAppConfigQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: githubAppConfigKeys.detail(orgId),
    queryFn: () => getGithubAppConfig(orgId)
  });
