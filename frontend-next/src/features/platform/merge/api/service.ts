'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Wired to the REAL response shape (`status`-keyed), not a
// guessed `outcome`/`errorCode` shape that never shipped in the backend — see `./types.ts`'s header comment for the full story.
//
// Endpoints: `GET /environments/{envId}/merge-preview`, `POST /environments/{envId}/merge`,
// `GET /environments/{envId}/merge-targets`, `GET /environments/{envId}/conflicts`,
// `POST /conflicts/{conflictId}/resolve`.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  ConflictDetail,
  GitlessFieldChoiceInput,
  GitlessMergePreview,
  MergeConflictSummary,
  MergeOutcome,
  MergeTarget
} from './types';

/** Gitless previews also carry `entries` (field-level detail, see `./types.ts`) — not in the generated spec yet. */
export async function getMergePreview(envId: string, targetEnvironmentId: string): Promise<GitlessMergePreview> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/merge-preview', {
    params: { path: { envId }, query: { targetEnvironmentId } }
  });
  if (error) throw error;
  return data as GitlessMergePreview;
}

/**
 * `GET /api/v1/environments/{envId}/merge-targets` — the environments this one can merge with
 * (gitless: its fork parent first, then its forks; git-backed: every other environment). Not in the
 * checked-in OpenAPI snapshot yet, hence the `as any` cast (same treatment as `getConflictDetail`).
 */
export async function getMergeTargets(envId: string): Promise<MergeTarget[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/environments/{envId}/merge-targets', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as MergeTarget[];
}

export interface MergeInput {
  targetEnvironmentId: string;
  viaPullRequest: boolean;
}

/**
 * Resolves with a `MergeOutcome` for all three real backend results, including `CONFLICT` — a
 * git merge conflict is a well-formed 409 response body (`{status: 'CONFLICT', conflictingFiles}`),
 * not a wrapped/unexpected exception, so it's returned as data here rather than thrown. Only a
 * genuinely unexpected error status throws.
 */
export async function mergeEnvironment(envId: string, input: MergeInput): Promise<MergeOutcome> {
  const { data, error, response } = await platformApi.POST('/api/v1/environments/{envId}/merge', {
    params: { path: { envId } },
    body: input
  });
  if (response.status === 409) {
    return error as unknown as MergeOutcome;
  }
  if (error) throw error;
  return data as unknown as MergeOutcome;
}

export async function getConflicts(envId: string): Promise<MergeConflictSummary[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/conflicts', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as unknown as MergeConflictSummary[];
}

/**
 * Git sync conflicts: `resolutionStrategy` is a recorded label. Gitless merge conflicts:
 * `keep-source` / `keep-target` for the whole entity, or `fields` with one choice per conflicting
 * path — the next merge applies it (`GitlessConflictService`).
 */
export async function resolveConflict(
  conflictId: string,
  resolutionStrategy: string,
  fields?: GitlessFieldChoiceInput[]
): Promise<MergeConflictSummary> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- `fields` not in the generated request schema yet
  const { data, error } = await post('/api/v1/conflicts/{conflictId}/resolve', {
    params: { path: { conflictId } },
    body: fields ? { resolutionStrategy, fields } : { resolutionStrategy }
  });
  if (error) throw error;
  return data as MergeConflictSummary;
}

/**
 * `GET /api/v1/conflicts/{conflictId}/detail` — not yet in the checked-in OpenAPI snapshot, so
 * `platformApi.GET` is cast through `as any` here, same treatment `github-app-config/api/service.ts`
 * gives its own not-yet-generated endpoint. Swap for a real generated call once
 * `bun run api:codegen` is re-run against a live backend carrying this route.
 */
export async function getConflictDetail(conflictId: string): Promise<ConflictDetail> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/conflicts/{conflictId}/detail', {
    params: { path: { conflictId } }
  });
  if (error) throw error;
  return data as ConflictDetail;
}
