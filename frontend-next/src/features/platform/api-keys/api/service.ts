'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `../../orgs/api/service.ts`'s comment for why.
// Endpoints: (`GET/POST /orgs/{orgId}/api-keys`, `DELETE /orgs/{orgId}/api-keys/{keyId}`).
// `getProviders` reads the real static catalog endpoint rather than a hard-coded provider list (`GET /api/v1/providers`, per
// `../../../../CLAUDE.md`'s "Platform Integration" section), whose `id`s (`OPENAI`, `ANTHROPIC`,
// `AZURE_OPENAI`, `BEDROCK`, `OLLAMA`, `OPENAI_COMPATIBLE`) match `CreateApiKeyRequest.provider`'s
// real enum values exactly (verified against `ModelConfigController.listProviders()` and
// `CreateApiKeyRequest`'s generated schema).

import { platformApi } from '@/lib/platform-api/typed-client';
import type { ApiKeyScope, ApiKeySummary, ProviderCatalogEntry } from '@/types/platform';

export async function getApiKeys(orgId: string): Promise<ApiKeySummary[]> {
  const { data, error } = await platformApi.GET('/api/v1/orgs/{orgId}/api-keys', {
    params: { path: { orgId } }
  });
  if (error) throw error;
  return (data ?? []) as ApiKeySummary[];
}

export async function getProviders(): Promise<ProviderCatalogEntry[]> {
  const { data, error } = await platformApi.GET('/api/v1/providers');
  if (error) throw error;
  return (data ?? []) as ProviderCatalogEntry[];
}

export interface CreateApiKeyInput {
  scope: ApiKeyScope;
  provider: string | null;
  name: string;
  plaintextValue: string;
}

export async function createApiKey(orgId: string, input: CreateApiKeyInput): Promise<ApiKeySummary> {
  const { data, error } = await platformApi.POST('/api/v1/orgs/{orgId}/api-keys', {
    params: { path: { orgId } },
    // `provider` is `null` for a PLATFORM-scoped key (this feature's own convention) — the generated request type only has it as an optional literal union with no
    // `null` member, so normalize to `undefined` here rather than widening the whole body's type.
    body: {
      scope: input.scope,
      provider: (input.provider ?? undefined) as 'OPENAI' | 'ANTHROPIC' | 'AZURE_OPENAI' | 'BEDROCK' | 'OLLAMA' | 'OPENAI_COMPATIBLE' | undefined,
      name: input.name,
      plaintextValue: input.plaintextValue
    }
  });
  if (error) throw error;
  return data as ApiKeySummary;
}

export async function revokeApiKey(orgId: string, keyId: string): Promise<void> {
  const { error } = await platformApi.DELETE('/api/v1/orgs/{orgId}/api-keys/{keyId}', {
    params: { path: { orgId, keyId } }
  });
  if (error) throw error;
}
