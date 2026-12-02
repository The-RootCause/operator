'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `orgs/api/service.ts`'s comment for why. Endpoints:
// (`GET /projects/{projectId}/environments`,
// `GET /environments/{envId}`, `POST /projects/{projectId}/environments`), plus
// `PATCH /environments/{envId}` for setting the environment's main/entry agent or (ADMIN) its
// `isProtected` flag (`EnvironmentController.update` on the backend).
//
// Shared across two features: the project overview page's environments grid (`getEnvironments`)
// and the "new environment" drawer (`createEnvironment`), and the environment overview page
// (`getEnvironment`, `updateEnvironment`); model-configs/merge pages also read
// `getEnvironments`/`getEnvironment` for their own environment-picker needs. Keep all environment
// reads/writes in this one file rather than re-deriving them per consuming feature.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { Environment, EnvironmentSyncSummary } from '@/types/platform';

export async function getEnvironments(projectId: string): Promise<Environment[]> {
  const { data, error } = await platformApi.GET('/api/v1/projects/{projectId}/environments', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return (data ?? []) as Environment[];
}

export async function getEnvironment(envId: string): Promise<Environment> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return data as Environment;
}

export interface CreateEnvironmentInput {
  name: string;
  /** Required for a git-backed project; omitted for a gitless one (the backend derives a virtual name). */
  branchName?: string;
  writeMode: 'DIRECT' | 'PULL_REQUEST';
  /**
   * Source environment id to fork the new environment's branch from (a real branch-from-branch
   * fork of that environment's current branch tip via the GitHub API). Optional — omitted for a
   * plain "new environment" create. New 4th body field on an existing, already-typed endpoint, so
   * no hand-typed escape hatch is needed here (unlike the brand-new endpoints in
   * `../../traffic-splits/api/service.ts`).
   */
  forkFromEnvironmentId?: string;
}

export async function createEnvironment(projectId: string, input: CreateEnvironmentInput): Promise<Environment> {
  const { data, error } = await platformApi.POST('/api/v1/projects/{projectId}/environments', {
    params: { path: { projectId } },
    body: input
  });
  if (error) throw error;
  return data as Environment;
}

/**
 * `PATCH /api/v1/environments/{envId}` body (`EnvironmentController.UpdateEnvironmentRequest`).
 * `mainAgentId` sets the main agent (permanent once set); `isProtected` is ADMIN-only (403
 * otherwise) — a body with only `isProtected` leaves the main agent alone.
 */
export type UpdateEnvironmentInput = { mainAgentId: string } | { isProtected: boolean };

/** `PATCH /api/v1/environments/{envId}` (`EnvironmentController.update`) — returns the updated environment. */
export async function updateEnvironment(envId: string, input: UpdateEnvironmentInput): Promise<Environment> {
  const { data, error } = await platformApi.PATCH('/api/v1/environments/{envId}', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return data as Environment;
}

/**
 * `GET /api/v1/environments/{envId}/sync-summary` — new endpoint (`EnvironmentController.syncSummary`),
 * added for the project overview page's "Live" column (published/drafted/conflict counts across an
 * environment's git-backed resources). Not yet in the generated `paths` type (same gap as
 * `environment-variables/api/service.ts`'s endpoints) — cast to `any` for the same reason; swap for
 * a real typed `platformApi.GET(...)` call once `bun run api:codegen` picks up the backend addition.
 */
export async function getEnvironmentSyncSummary(envId: string): Promise<EnvironmentSyncSummary> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this function's comment.
  const get = platformApi.GET as any;
  const { data, error } = await get('/api/v1/environments/{envId}/sync-summary', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return data as EnvironmentSyncSummary;
}

/**
 * `DELETE /api/v1/environments/{envId}` (`EnvironmentController.delete`, ADMIN) — not in the
 * generated `paths` yet, same `as any` cast as `updateEnvironment`. 409 `DEFAULT_ENVIRONMENT` for
 * the default environment; 409 `HAS_FORKS` (forks in `usedBy`) unless `confirmForks`.
 */
export async function deleteEnvironment(envId: string, confirmForks = false): Promise<void> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this function's comment.
  const del = platformApi.DELETE as any;
  const { error } = await del('/api/v1/environments/{envId}', {
    params: { path: { envId }, query: confirmForks ? { confirmForks: true } : {} }
  });
  if (error) throw error;
}

/** A `HAS_FORKS` refusal's forks, or null for any other error. */
export function forksBlockingDelete(error: unknown): { id: string; name: string; branchName: string }[] | null {
  if (!error || typeof error !== 'object') return null;
  const body = error as { errorCode?: unknown; usedBy?: unknown };
  if (body.errorCode !== 'HAS_FORKS' || !Array.isArray(body.usedBy)) return null;
  return body.usedBy as { id: string; name: string; branchName: string }[];
}
