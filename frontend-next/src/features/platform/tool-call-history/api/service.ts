'use client';

// Real backend call via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. `GET /api/v1/environments/{envId}/tool-call-history` is a
// brand-new endpoint (already deployed and live-verified against the real dev stack) that predates
// the checked-in OpenAPI snapshot — same `as any` cast treatment `knowledge-bases/api/service.ts`
// and `github-app-config/api/service.ts` already give their own not-yet-generated endpoints. Swap
// for a real generated call once `bun run api:codegen` is re-run against a backend carrying this
// route.
//
// Known, documented backend limitation (not a bug, don't try to work around it here): this only
// ever contains DIRECT tool calls an agent made itself — never a delegated subagent's own tool
// calls, an architectural gap in how delegation tracing works today.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { ToolCallHistoryEntry, ToolCallHistoryFilters } from './types';

export async function getToolCallHistory(
  envId: string,
  filters: ToolCallHistoryFilters = {}
): Promise<ToolCallHistoryEntry[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/environments/{envId}/tool-call-history', {
    params: {
      path: { envId },
      query: {
        agentId: filters.agentId,
        toolName: filters.toolName,
        success: filters.success,
        from: filters.from,
        to: filters.to,
        limit: filters.limit
      }
    }
  });
  if (error) throw error;
  return (data ?? []) as ToolCallHistoryEntry[];
}
