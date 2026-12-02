import { queryOptions } from '@tanstack/react-query';
import { getTool, getToolReachability, getTools } from './service';

export const toolKeys = {
  all: ['tools'] as const,
  list: (envId: string) => [...toolKeys.all, 'list', envId] as const,
  detail: (envId: string, toolId: string) => [...toolKeys.all, 'detail', envId, toolId] as const
};

export const toolsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: toolKeys.list(envId),
    queryFn: () => getTools(envId)
  });

/**
 * Not gated on `toolId !== 'new'` here — the
 * "new tool" route has no detail to fetch at all, so the editor view opts out of this query
 * entirely (`enabled: false` override at the call site) rather than baking route semantics into
 * the shared query-options factory.
 */
export const toolQueryOptions = (envId: string, toolId: string) =>
  queryOptions({
    queryKey: toolKeys.detail(envId, toolId),
    queryFn: () => getTool(envId, toolId)
  });

/**
 * The Remove-button confirm dialog's blocking safety check — same lazy-while-open treatment as
 * `agents/api/queries.ts`'s `agentReachabilityQueryOptions`, own key factory for the same reason.
 */
export const toolReachabilityKeys = {
  all: ['tool-reachability'] as const,
  detail: (envId: string, toolId: string) => [...toolReachabilityKeys.all, envId, toolId] as const
};

export const toolReachabilityQueryOptions = (envId: string, toolId: string) =>
  queryOptions({
    queryKey: toolReachabilityKeys.detail(envId, toolId),
    queryFn: () => getToolReachability(envId, toolId)
  });
