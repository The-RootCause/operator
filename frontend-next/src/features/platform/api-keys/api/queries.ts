import { queryOptions } from '@tanstack/react-query';
import { platformApi } from '@/lib/platform-api/typed-client';
import { getApiKeys, getProviders } from './service';

export const apiKeyKeys = {
  all: ['api-keys'] as const,
  list: (orgId: string) => [...apiKeyKeys.all, 'list', orgId] as const
};

export const apiKeysQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: apiKeyKeys.list(orgId),
    queryFn: () => getApiKeys(orgId)
  });

export const providerCatalogKeys = {
  all: ['providers'] as const
};

export const providersQueryOptions = () =>
  queryOptions({
    queryKey: providerCatalogKeys.all,
    queryFn: () => getProviders()
  });

/**
 * The signed-in user (`GET /bff/session`) — used to show a principal id that is *you* by name
 * ("Dev User") instead of a raw subject UUID (API key "Created by", audit-log actors). Other
 * principals have no lookup endpoint and stay as-is.
 */
export const sessionUserQueryOptions = () =>
  queryOptions({
    queryKey: ['bff-session-user'] as const,
    queryFn: async () => {
      const { data, error } = await platformApi.GET('/bff/session');
      if (error) throw error;
      const user = (data as { user?: { id?: string; name?: string; email?: string } } | undefined)?.user;
      return { id: user?.id ?? null, name: user?.name ?? null, email: user?.email ?? null };
    },
    staleTime: 5 * 60 * 1000
  });
