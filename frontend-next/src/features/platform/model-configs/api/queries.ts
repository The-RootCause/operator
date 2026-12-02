import { queryOptions, useQuery } from '@tanstack/react-query';
import {
  getModelCapabilities,
  getModelConfig,
  getModelConfigs,
  getOrgApiKeys,
  getProviders
} from './service';

// Project-scoped, not environment-scoped — a model config is usable by every environment within
// its project. See `api/service.ts`'s header comment for the backend contract this targets.
export const modelConfigKeys = {
  all: ['model-configs'] as const,
  list: (projectId: string) => [...modelConfigKeys.all, 'list', projectId] as const,
  detail: (projectId: string, id: string) =>
    [...modelConfigKeys.all, 'detail', projectId, id] as const
};

export const modelConfigsQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: modelConfigKeys.list(projectId),
    queryFn: () => getModelConfigs(projectId)
  });

export const modelConfigQueryOptions = (projectId: string, id: string) =>
  queryOptions({
    queryKey: modelConfigKeys.detail(projectId, id),
    queryFn: () => getModelConfig(projectId, id)
  });

export const providersQueryOptions = () =>
  queryOptions({
    queryKey: ['providers'] as const,
    queryFn: () => getProviders()
  });

export const orgApiKeysQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: ['api-keys', 'list', orgId] as const,
    queryFn: () => getOrgApiKeys(orgId)
  });

/**
 * Gated on both `provider` and `modelName` being non-empty by the caller (via `enabled`) — a blank
 * `modelName` is a valid, meaningful request on the backend side (it just can't match a
 * model-specific override, see `ModelCapabilityService.resolve`'s javadoc), but the frontend has no
 * use for capabilities of "no model picked yet".
 */
export const modelCapabilitiesQueryOptions = (provider: string, modelName: string) =>
  queryOptions({
    queryKey: ['model-capabilities', provider, modelName] as const,
    queryFn: () => getModelCapabilities(provider, modelName)
  });

/** Convenience hook bundling the `enabled` gating above with the query itself. */
export function useModelCapabilities(provider: string, modelName: string) {
  return useQuery({
    ...modelCapabilitiesQueryOptions(provider, modelName),
    enabled: provider.length > 0 && modelName.length > 0
  });
}
