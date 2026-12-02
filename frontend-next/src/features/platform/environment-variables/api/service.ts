'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. `GET/POST/PUT/DELETE /api/v1/environments/{envId}/variables`.
// None of these endpoints are in the generated `paths` type yet, so every call here casts the
// relevant `platformApi` verb to `any` before calling it — swap for real, fully-typed calls once
// `bun run api:codegen` picks them up (verify the request/response shapes then too).
//
// Writes go through the git change path (`docs/environment-declarations.md`): the variable schema
// (key, type, secret flag, description) lives in `variables.yaml`, values stay in Postgres. In a
// protected environment create/update answer 202 with `pendingPrUrl` set (create: `id: null`) and
// delete answers 202 with no body — nothing changes until the pull request merges.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { EnvVar } from '../lib/variable-schema';

export async function getEnvironmentVariables(envId: string): Promise<EnvVar[]> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const get = platformApi.GET as any;
  const { data, error } = await get('/api/v1/environments/{envId}/variables', { params: { path: { envId } } });
  if (error) throw error;
  return (data ?? []) as EnvVar[];
}

export interface CreateEnvironmentVariableInput {
  key: string;
  value: string;
  isSecret: boolean;
  /** `string` | `number` | `boolean` | `json`; omitted = `string`. */
  type?: string;
  description?: string | null;
}

export async function createEnvironmentVariable(envId: string, input: CreateEnvironmentVariableInput): Promise<EnvVar> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/environments/{envId}/variables', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return data as EnvVar;
}

// The backend's PUT writes `key` back onto the row — omitting it 500s (NOT NULL `key`), so every
// update re-sends the unchanged key. A `null` value keeps the stored one; omitted
// `type`/`description` keep the current ones.
export interface UpdateEnvironmentVariableInput {
  key: string;
  value: string | null;
  isSecret: boolean;
  type?: string;
  description?: string | null;
}

export async function updateEnvironmentVariable(
  envId: string,
  variableId: string,
  input: UpdateEnvironmentVariableInput
): Promise<EnvVar> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const put = platformApi.PUT as any;
  const { data, error } = await put('/api/v1/environments/{envId}/variables/{variableId}', {
    params: { path: { envId, variableId } },
    body: input
  });
  if (error) throw error;
  return data as EnvVar;
}

/** `proposed`: the removal was proposed as a pull request (202), the variable still exists. */
export async function deleteEnvironmentVariable(envId: string, variableId: string): Promise<{ proposed: boolean }> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const del = platformApi.DELETE as any;
  const { error, response } = await del('/api/v1/environments/{envId}/variables/{variableId}', {
    params: { path: { envId, variableId } }
  });
  if (error) throw error;
  return { proposed: (response as Response | undefined)?.status === 202 };
}
