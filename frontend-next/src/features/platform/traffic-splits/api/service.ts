'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. New area: `GET/POST/PUT/DELETE
// /api/v1/environments/{envId}/traffic-splits`, added by a concurrent backend pass. None of these
// four endpoints are in the generated `paths` type yet, so every call here casts the relevant
// `platformApi` verb to `any` before calling it — same pattern (and the same reasoning) as
// `../../environment-variables/api/service.ts`'s header comment — swap for real, fully-typed
// `platformApi.<verb>('/api/v1/environments/{envId}/traffic-splits', ...)` calls once
// `bun run api:codegen` picks up the backend's addition (verify the request/response shapes
// against the regenerated types at that point too, not just the path).
//
// `envId` in the path is always the SOURCE environment, matching the merge feature's
// `envId`-is-always-source convention — see `../../merge/api/service.ts`.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { TrafficSplitInput, TrafficSplitSummary } from '@/types/platform';

export async function getTrafficSplits(envId: string): Promise<TrafficSplitSummary[]> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const get = platformApi.GET as any;
  const { data, error } = await get('/api/v1/environments/{envId}/traffic-splits', { params: { path: { envId } } });
  if (error) throw error;
  return (data ?? []) as TrafficSplitSummary[];
}

export async function createTrafficSplit(envId: string, input: TrafficSplitInput): Promise<TrafficSplitSummary> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/environments/{envId}/traffic-splits', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return data as TrafficSplitSummary;
}

/** `PUT` requires the FULL object (`targetEnvironmentId` + `percentage` + `enabled`), not a partial patch. */
export async function updateTrafficSplit(
  envId: string,
  splitId: string,
  input: TrafficSplitInput
): Promise<TrafficSplitSummary> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const put = platformApi.PUT as any;
  const { data, error } = await put('/api/v1/environments/{envId}/traffic-splits/{splitId}', {
    params: { path: { envId, splitId } },
    body: input
  });
  if (error) throw error;
  return data as TrafficSplitSummary;
}

export async function deleteTrafficSplit(envId: string, splitId: string): Promise<void> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const del = platformApi.DELETE as any;
  const { error } = await del('/api/v1/environments/{envId}/traffic-splits/{splitId}', {
    params: { path: { envId, splitId } }
  });
  if (error) throw error;
}
