'use client';

// Runtime API keys for a project (`RuntimeApiKeyController`, ADMIN+ for every verb, including the
// list). Real backend calls via the codegen'd, typed `openapi-fetch` client — these endpoints are in
// the generated spec, so no `as any` cast is needed.
// Endpoints: `GET/POST /api/v1/projects/{projectId}/runtime-api-keys`,
// `DELETE /api/v1/projects/{projectId}/runtime-api-keys/{keyId}` (sets `revokedAt`, 204).

import { platformApi } from '@/lib/platform-api/typed-client';
import type { IssuedRuntimeApiKey, RuntimeApiKeySummary } from '@/types/platform';

export async function getRuntimeApiKeys(projectId: string): Promise<RuntimeApiKeySummary[]> {
  const { data, error } = await platformApi.GET('/api/v1/projects/{projectId}/runtime-api-keys', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return (data ?? []) as RuntimeApiKeySummary[];
}

/** Returns the plaintext secret exactly once — the caller must show it and then drop it. */
export async function createRuntimeApiKey(projectId: string, name: string): Promise<IssuedRuntimeApiKey> {
  const { data, error } = await platformApi.POST('/api/v1/projects/{projectId}/runtime-api-keys', {
    params: { path: { projectId } },
    body: { name }
  });
  if (error) throw error;
  return data as IssuedRuntimeApiKey;
}

export async function revokeRuntimeApiKey(projectId: string, keyId: string): Promise<void> {
  const { error } = await platformApi.DELETE('/api/v1/projects/{projectId}/runtime-api-keys/{keyId}', {
    params: { path: { projectId, keyId } }
  });
  if (error) throw error;
}
