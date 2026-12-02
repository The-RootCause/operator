'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Endpoints:
//   `GET/POST /projects/{projectId}/model-configs`, `GET/PUT/DELETE .../model-configs/{id}`,
//   `GET /providers`, `POST /model-configs/test-connection`.
//
// Model configs moved from environment-scoping to project-scoping on the backend — a model config
// is now usable by every environment within its project, not just one. The generated OpenAPI
// snapshot (`src/types/generated/platform-api.d.ts`) still only declares the old
// `/environments/{envId}/model-configs` paths (the snapshot hasn't been recaptured since the
// backend change), so the five project-scoped functions
// below go through `platformApi.GET/POST/PUT/DELETE as any` — same not-yet-in-spec treatment
// `knowledge-bases/api/service.ts`/`github-app-config/api/service.ts` already document for their
// own endpoints. Re-run `bun run api:codegen` against a live backend to pick these up for real,
// then drop the casts.
//
// `GET /providers` is fetched live here (no hardcoded provider list) specifically so a newly
// backend-enabled provider — e.g. AZURE_OPENAI, which the real `ChatModelFactoryImpl`/
// `ModelConfigController` marks `comingSoon: false` — shows up in the picker
// without a frontend code change.
//
// `getOrgApiKeys`/`createApiKey` are intentionally minimal here (not a full `api-keys` feature) —
// only what the model-config editor's "use existing / enter new key" section needs. A full
// org-scoped API keys admin page is its own separate migration item per root
// `frontend-next/CLAUDE.md`'s "Domain resources to migrate" priority order.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  ApiKeySummary,
  LlmModelConfig,
  LlmModelConfigParams,
  ModelTestResult,
  ProviderCatalogEntry
} from '@/types/platform';

export async function getModelConfigs(projectId: string): Promise<LlmModelConfig[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header comment
  const { data, error } = await get('/api/v1/projects/{projectId}/model-configs', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return (data ?? []) as LlmModelConfig[];
}

export async function getModelConfig(projectId: string, id: string): Promise<LlmModelConfig> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header comment
  const { data, error } = await get('/api/v1/projects/{projectId}/model-configs/{id}', {
    params: { path: { projectId, id } }
  });
  if (error) throw error;
  return data as LlmModelConfig;
}

export interface SaveModelConfigInput {
  provider: string;
  modelName: string;
  /** Portable name used by git-tracked definitions; omitted = derive (create) / keep (update). */
  slug?: string;
  params: LlmModelConfigParams;
  apiKeyId: string | null;
  /**
   * Fallback model chain fields — real `ModelConfigRequest` fields as of `bun run api:codegen`
   * against the live backend (`ModelConfigController`/`ModelConfigQueryService`'s fallback-model-
   * chains feature: self-referential FK + save-time cycle-detection validation on
   * `fallbackModelConfigId`, a 400 with a clear message on rejection — see
   * `getApiErrorMessage` below). The `as any` casts on the `platformApi.POST`/`PUT` calls below are
   * unrelated to these fields — they're for `provider`, whose generated literal-union type is
   * narrower than the live `/providers` catalog's string ids.
   */
  fallbackModelConfigId: string | null;
  maxRetries: number;
  retryInitialDelayMs: number;
  retryBackoffMultiplier: number;
}

/**
 * Extracts a readable message from a thrown `platformApi` error — the `openapi-fetch` client
 * throws the parsed response body as-is (see this file's `if (error) throw error;` call sites),
 * and every intentional 400/404 from the backend's `GlobalExceptionHandler` is shaped
 * `{errorCode, message}` (`backend/platform-api/.../GlobalExceptionHandler.java`) — e.g. the
 * fallback-chain cycle-detection rejection. Returns `undefined` for anything else (a network
 * error, an unexpected 500) so the caller can fall back to a generic toast instead of surfacing
 * something unhelpful as if it were a real validation message.
 */
export function getApiErrorMessage(error: unknown): string | undefined {
  if (
    error &&
    typeof error === 'object' &&
    'message' in error &&
    typeof (error as { message: unknown }).message === 'string'
  ) {
    return (error as { message: string }).message;
  }
  return undefined;
}

export async function createModelConfig(
  projectId: string,
  input: SaveModelConfigInput
): Promise<LlmModelConfig> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header comment
  const { data, error } = await post('/api/v1/projects/{projectId}/model-configs', {
    params: { path: { projectId } },
    body: input
  });
  if (error) throw error;
  return data as LlmModelConfig;
}

export async function updateModelConfig(
  projectId: string,
  id: string,
  input: SaveModelConfigInput
): Promise<LlmModelConfig> {
  const put = platformApi.PUT as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header comment
  const { data, error } = await put('/api/v1/projects/{projectId}/model-configs/{id}', {
    params: { path: { projectId, id } },
    body: input
  });
  if (error) throw error;
  return data as LlmModelConfig;
}

export async function deleteModelConfig(projectId: string, id: string): Promise<void> {
  const del = platformApi.DELETE as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header comment
  const { error } = await del('/api/v1/projects/{projectId}/model-configs/{id}', {
    params: { path: { projectId, id } }
  });
  if (error) throw error;
}

export async function getProviders(): Promise<ProviderCatalogEntry[]> {
  const { data, error } = await platformApi.GET('/api/v1/providers');
  if (error) throw error;
  return (data ?? []) as ProviderCatalogEntry[];
}

export interface TestConnectionInput {
  provider: string;
  modelName: string;
  params: LlmModelConfigParams;
  apiKeyId?: string;
  plaintextApiKey?: string;
}

/**
 * Always resolves with a 200 — success/failure lives in the response body, not the status code
 * (`backend/CLAUDE.md`'s documented gotcha). Never throws for a failed connection test, only for
 * a genuinely malformed request (e.g. neither/both of apiKeyId/plaintextApiKey set, a real 400).
 */
export async function testModelConnection(input: TestConnectionInput): Promise<ModelTestResult> {
  const { data, error } = await platformApi.POST('/api/v1/model-configs/test-connection', {
    // oxlint-disable-next-line no-explicit-any -- generated request body type is narrower than the live provider catalog's `id` values
    body: input as any
  });
  if (error) throw error;
  return data as unknown as ModelTestResult;
}

/**
 * `GET /api/v1/model-capabilities` — a small, fully additive sibling to `GET /providers` above,
 * answering "which of `ModelConfig.params()`'s knobs does this provider/model actually accept"
 * (e.g. OpenAI's `o1`/`o3`/`o4`/`gpt-5` reasoning-model families reject `temperature` outright at
 * the real API level — see `backend/platform-application/.../ModelCapabilityService`'s javadoc for
 * the full, deliberately-non-exhaustive rule table). Drives which of the quick-settings modal's
 * fields (`model-config-settings-modal.tsx`) render at all, rather than showing a control the
 * backend would reject. Not in the checked-in OpenAPI snapshot yet (landed by a concurrent backend
 * pass) — same `as any`-cast treatment as `knowledge-bases/api/service.ts` gives its own
 * not-yet-generated endpoints. `provider` is a real backend enum (`Provider`), but passed as the
 * live catalog's string id, same treatment every other provider-carrying call in this file gives it.
 */
export interface ModelCapabilities {
  supportsTemperature: boolean;
  supportsMaxTokens: boolean;
}

export async function getModelCapabilities(
  provider: string,
  modelName: string
): Promise<ModelCapabilities> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/model-capabilities', {
    params: { query: { provider, modelName } }
  });
  if (error) throw error;
  return data as ModelCapabilities;
}

// ---- Minimal org API keys (see header comment) -----------------------------

export async function getOrgApiKeys(orgId: string): Promise<ApiKeySummary[]> {
  const { data, error } = await platformApi.GET('/api/v1/orgs/{orgId}/api-keys', {
    params: { path: { orgId } }
  });
  if (error) throw error;
  return (data ?? []) as ApiKeySummary[];
}

export interface CreateApiKeyInput {
  provider: string;
  name: string;
  plaintextKey: string;
}

export async function createApiKey(
  orgId: string,
  input: CreateApiKeyInput
): Promise<ApiKeySummary> {
  const { data, error } = await platformApi.POST('/api/v1/orgs/{orgId}/api-keys', {
    params: { path: { orgId } },
    body: {
      scope: 'PROVIDER',
      // oxlint-disable-next-line no-explicit-any -- generated request body type is narrower than the live provider catalog's `id` values
      provider: input.provider as any,
      name: input.name,
      plaintextValue: input.plaintextKey
    }
  });
  if (error) throw error;
  return data as ApiKeySummary;
}
