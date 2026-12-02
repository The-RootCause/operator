'use client';

/**
 * Models & data connections — API layer for `docs/integrations-contract.md` (v2). One function per
 * endpoint. The endpoints aren't in the checked-in OpenAPI snapshot yet, so calls go through
 * `platformApi.GET/POST/PUT/DELETE as any` (same treatment `knowledge-bases/api/service.ts` and
 * `model-configs/api/service.ts` give their not-yet-generated endpoints).
 *
 * Matches the backend's ConnectionsController, ModelConnectionController, RerankerController and
 * VectorDatabaseController; the adapters below normalise the real DTOs into `../types.ts`.
 */

import { getEnvironments } from '@/features/platform/environments/api/service';
import { getEnvironmentVariables } from '@/features/platform/environment-variables/api/service';
import { getEnvironmentKnowledgeBase } from '@/features/platform/knowledge-bases/api/service';
import { getModelConfigs } from '@/features/platform/model-configs/api/service';
import { platformApi } from '@/lib/platform-api/typed-client';
import { fallbackProviderFields, type ProviderFieldSchema } from '../provider-fields';
import type {
  CatalogEntry,
  ConnectionSummary,
  ConnectionType,
  CredentialInput,
  DiscoverResult,
  ModelConnectionDeleteImpact,
  ModelConnectionDetail,
  ModelConnectionPayload,
  ModelSelection,
  ModelTestResult,
  RerankerDetail,
  RerankerModelCard,
  RerankerPayload,
  RerankerTestResult,
  VectorDbDetail,
  VectorDbField,
  VectorDbPayload,
  VectorTestResult,
  VerifyCredentialsResult
} from '../types';

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoints not in the generated spec yet, see header */
const api = platformApi as any;

async function call<T>(p: Promise<{ data?: unknown; error?: unknown }>): Promise<T> {
  const { data, error } = await p;
  if (error) throw error;
  return data as T;
}
/* eslint-enable @typescript-eslint/no-explicit-any */

// ---- catalog page ------------------------------------------------------------------------------

export async function getConnections(projectId: string, type?: ConnectionType): Promise<ConnectionSummary[]> {
  return call(
    api.GET('/api/v1/projects/{projectId}/connections', { params: { path: { projectId }, query: type ? { type } : {} } })
  );
}

export async function getCatalog(projectId: string, type?: ConnectionType): Promise<CatalogEntry[]> {
  return call(
    api.GET('/api/v1/projects/{projectId}/connections/catalog', {
      params: { path: { projectId }, query: type ? { type } : {} }
    })
  );
}

// ---- real-DTO adapters -------------------------------------------------------------------------
// The wizards keep provider connection-field values in `extra` (keyed by the field schema's keys).
// Backend DTOs (verified against ModelConnectionDtos / RerankerPayload / VectorDatabasePayload):
//  - model connections take them FLAT (`baseUrl`, `apiVersion`, `region`, `cloudProject`);
//  - rerankers take them in `config` (`extra` is an accepted alias; `config` wins) — unknown keys 400;
//  - vector databases take them in `connection`.

type WithExtra = { extra?: Record<string, string> };

function flattenExtra<T extends WithExtra>(body: T): Omit<T, 'extra'> {
  const { extra, ...rest } = body;
  return { ...rest, ...extra };
}

function rerankerBody<T extends RerankerPayload>(body: T) {
  const { extra, baseUrl, config, ...rest } = body as T & { config?: Record<string, string> };
  const merged = { ...extra, ...(baseUrl ? { baseUrl } : {}), ...config };
  return { ...rest, ...(Object.keys(merged).length ? { config: merged } : {}) };
}

interface RealModelConnectionView {
  id: string;
  provider: string;
  name: string;
  credentialRef: string | null;
  credentialMode?: string | null;
  baseUrl?: string | null;
  apiVersion?: string | null;
  region?: string | null;
  cloudProject?: string | null;
  models: { modelConfigId?: string; id: string; kind?: string; enabled: boolean; role?: string | null; contextTokens?: number | null; dimensions?: number | null }[];
  limits: ModelConnectionPayload['limits'] | null;
  fallback: ModelConnectionPayload['fallback'];
  environments: (ConnectionSummary['environments'][number] & { keyHint?: string | null })[];
  lastTest?: { status: string; at?: string | null; failedEnvironment?: string | null } | null;
}

function toModelDetail(v: RealModelConnectionView): ModelConnectionDetail {
  const extra: Record<string, string> = {};
  for (const k of ['apiVersion', 'region', 'cloudProject'] as const) if (v[k]) extra[k] = v[k] as string;
  if (v.baseUrl) extra.baseUrl = v.baseUrl;
  const envs = v.environments ?? [];
  return {
    id: v.id,
    provider: v.provider,
    name: v.name,
    credentialRef: v.credentialRef,
    credentialMode: v.credentialMode ?? null,
    baseUrl: v.baseUrl ?? null,
    extra,
    models: (v.models ?? []).map((m) => ({ id: m.id, enabled: m.enabled, role: (m.role as ModelSelection['role']) ?? null })),
    limits: v.limits ?? { maxOutputTokens: 2048, timeoutSeconds: 30, retries: 2 },
    fallback: v.fallback ?? null,
    environments: envs.map((e) => ({ environmentId: e.environmentId, enabled: e.enabled })),
    environmentStatus: envs.map(({ keyHint: _k, ...e }) => ({ ...e, problem: e.problem ?? null })),
    keyHint: envs.find((e) => e.keyHint)?.keyHint ?? null,
    discoveredTotal: null
  };
}

// ---- language models ---------------------------------------------------------------------------

export interface ModelCredentialRequest extends CredentialInput {
  provider: string;
}

export async function verifyModelCredentials(projectId: string, body: ModelCredentialRequest): Promise<VerifyCredentialsResult> {
  return call(
    api.POST('/api/v1/projects/{projectId}/model-connections/verify-credentials', {
      params: { path: { projectId } },
      body: flattenExtra(body as ModelCredentialRequest & WithExtra)
    })
  );
}

export async function discoverModels(projectId: string, body: ModelCredentialRequest): Promise<DiscoverResult> {
  return call(
    api.POST('/api/v1/projects/{projectId}/model-connections/discover', {
      params: { path: { projectId } },
      body: flattenExtra(body as ModelCredentialRequest & WithExtra)
    })
  );
}

export interface ModelTestRequest extends ModelConnectionPayload {
  prompt: string;
  asAgentId: string | null;
}

export async function testModelConnection(projectId: string, body: ModelTestRequest): Promise<ModelTestResult> {
  return call(
    api.POST('/api/v1/projects/{projectId}/model-connections/test', { params: { path: { projectId } }, body: flattenExtra(body) })
  );
}

export async function getModelConnection(id: string): Promise<ModelConnectionDetail> {
  return toModelDetail(await call<RealModelConnectionView>(api.GET('/api/v1/model-connections/{id}', { params: { path: { id } } })));
}

export async function createModelConnection(projectId: string, body: ModelConnectionPayload): Promise<ModelConnectionDetail> {
  return toModelDetail(
    await call<RealModelConnectionView>(
      api.POST('/api/v1/projects/{projectId}/model-connections', { params: { path: { projectId } }, body: flattenExtra(body) })
    )
  );
}

export async function updateModelConnection(id: string, body: ModelConnectionPayload): Promise<ModelConnectionDetail> {
  return toModelDetail(
    await call<RealModelConnectionView>(api.PUT('/api/v1/model-connections/{id}', { params: { path: { id } }, body: flattenExtra(body) }))
  );
}

export async function deleteModelConnection(id: string): Promise<void> {
  await call(api.DELETE('/api/v1/model-connections/{id}', { params: { path: { id } } }));
}

/** What deleting the connection does to the project defaults (named in the delete confirmation). */
export async function getModelConnectionDeleteImpact(id: string): Promise<ModelConnectionDeleteImpact> {
  return call(api.GET('/api/v1/model-connections/{id}/delete-impact', { params: { path: { id } } }));
}

// ---- rerankers ---------------------------------------------------------------------------------

export async function getRerankerModels(provider: string): Promise<RerankerModelCard[]> {
  return call(api.GET('/api/v1/rerankers/catalog/{provider}/models', { params: { path: { provider } } }));
}

/** Credentials step of the reranker wizard; `model` is the model the key is checked against. */
export interface RerankerVerifyRequest extends ModelCredentialRequest {
  model?: string | null;
}

/**
 * `POST /projects/{id}/rerankers/verify-credentials` (`RerankerController.verify` →
 * `RerankerService.verify`): takes the RerankerPayload shape, resolves the key (pasted value, else
 * `credentialRef` in the project's default environment) and scores one tiny query/passage pair.
 * Always 200; `{ok:false, message}` when the key, URL or model is wrong. Never records a test run.
 */
export async function verifyRerankerCredentials(projectId: string, body: RerankerVerifyRequest): Promise<VerifyCredentialsResult> {
  const { model, ...rest } = body;
  return call(
    api.POST('/api/v1/projects/{projectId}/rerankers/verify-credentials', {
      params: { path: { projectId } },
      body: rerankerBody({ ...rest, model: model ?? '' } as unknown as RerankerPayload)
    })
  );
}

export interface RerankerTestRequest extends RerankerPayload {
  question: string;
  knowledgeBaseId: string;
}

export async function testReranker(projectId: string, body: RerankerTestRequest): Promise<RerankerTestResult> {
  return call(api.POST('/api/v1/projects/{projectId}/rerankers/test', { params: { path: { projectId } }, body: rerankerBody(body) }));
}

export async function getReranker(id: string): Promise<RerankerDetail> {
  const v = await call<RerankerDetail & { config?: Record<string, unknown> | null }>(
    api.GET('/api/v1/rerankers/{id}', { params: { path: { id } } })
  );
  return toRerankerDetail(v);
}

export async function createReranker(projectId: string, body: RerankerPayload): Promise<RerankerDetail> {
  return toRerankerDetail(
    await call(api.POST('/api/v1/projects/{projectId}/rerankers', { params: { path: { projectId } }, body: rerankerBody(body) }))
  );
}

export async function updateReranker(id: string, body: RerankerPayload): Promise<RerankerDetail> {
  return toRerankerDetail(await call(api.PUT('/api/v1/rerankers/{id}', { params: { path: { id } }, body: rerankerBody(body) })));
}

/** RerankerView → RerankerDetail: `config` values surface as `extra` (+ `baseUrl`) for the wizard. */
function toRerankerDetail(v: RerankerDetail & { config?: Record<string, unknown> | null }): RerankerDetail {
  const config = Object.fromEntries(Object.entries(v.config ?? {}).map(([k, x]) => [k, String(x ?? '')]));
  return {
    ...v,
    keyHint: v.keyHint ?? null,
    baseUrl: config.baseUrl ?? v.baseUrl ?? null,
    extra: config,
    attachKnowledgeBaseIds: v.attachKnowledgeBaseIds ?? []
  } as RerankerDetail;
}

export async function deleteReranker(id: string): Promise<void> {
  await call(api.DELETE('/api/v1/rerankers/{id}', { params: { path: { id } } }));
}

// ---- vector databases --------------------------------------------------------------------------

export async function getVectorDbFields(projectId: string, provider: string): Promise<VectorDbField[]> {
  return call(
    api.GET('/api/v1/projects/{projectId}/vector-databases/catalog/{provider}/fields', { params: { path: { projectId, provider } } })
  );
}

/** One environment's collection name exactly as the backend's test/save/runtime will use it. */
export interface VectorDbCollectionName {
  environmentId: string;
  envName: string;
  collectionName: string;
}

/**
 * Per-environment collection names, with the provider's own normalization applied (Pinecone
 * `x__main` becomes `x-main`): the wizard previews these instead of guessing.
 */
export async function getVectorDbCollectionNames(
  projectId: string,
  provider: string,
  collection: string,
  separatePerEnvironment: boolean
): Promise<VectorDbCollectionName[]> {
  return call(
    api.GET('/api/v1/projects/{projectId}/vector-databases/catalog/{provider}/collection-names', {
      params: { path: { projectId, provider }, query: { collection, separatePerEnvironment } }
    })
  );
}

export interface VectorDbTestRequest extends VectorDbPayload {
  environmentIds?: string[];
}

export async function testVectorDb(projectId: string, body: VectorDbTestRequest): Promise<VectorTestResult> {
  return call(api.POST('/api/v1/projects/{projectId}/vector-databases/test', { params: { path: { projectId } }, body }));
}

export async function getVectorDb(id: string): Promise<VectorDbDetail> {
  return call(api.GET('/api/v1/vector-databases/{id}', { params: { path: { id } } }));
}

export async function createVectorDb(projectId: string, body: VectorDbPayload): Promise<VectorDbDetail> {
  return call(api.POST('/api/v1/projects/{projectId}/vector-databases', { params: { path: { projectId } }, body }));
}

export async function updateVectorDb(id: string, body: VectorDbPayload): Promise<VectorDbDetail> {
  return call(api.PUT('/api/v1/vector-databases/{id}', { params: { path: { id } }, body }));
}

export async function deleteVectorDb(id: string): Promise<void> {
  await call(api.DELETE('/api/v1/vector-databases/{id}', { params: { path: { id } } }));
}

// ---- lookups the wizards compose from existing endpoints ---------------------------------------
// (Real adapter: built from existing model-config / KB / environment-variable endpoints, nothing
// new on the backend. Mock: the design's example data.)


/** A model a fallback / embedding select can point at (one `model_configs` row). */
export interface ModelConfigOption {
  modelConfigId: string;
  provider: string;
  connectionName: string;
  modelId: string;
  kind: 'CHAT' | 'EMBEDDING';
  dimensions: number | null;
  /** Owning language-model connection (null: a config not wrapped by a connection). */
  connectionId?: string | null;
  /** Project default role this model holds (`DEFAULT_CHAT` / `DEFAULT_EMBEDDING`), else null. */
  role?: ModelSelection['role'];
  /**
   * The owning connection's last test passed and no enabled environment reports a credential
   * problem. Unknown (no connection) counts as not healthy: such a model is offered, never preselected.
   */
  healthy?: boolean;
  /** The owning connection's own `lastTest.status` (`PASSED` / `FAILED`), null when never tested. */
  lastTestStatus?: string | null;
  /** Some enabled environment of the owning connection has no usable key (missing / invalid / problem). */
  credentialProblem?: boolean;
}

const EMBEDDING_DIMS: Record<string, number> = {
  'text-embedding-3-large': 3072,
  'text-embedding-3-small': 1536,
  'text-embedding-ada-002': 1536,
  'nomic-embed-text': 768,
  'mxbai-embed-large': 1024
};

const PROVIDER_NAMES: Record<string, string> = {
  OPENAI: 'OpenAI',
  ANTHROPIC: 'Anthropic',
  AZURE_OPENAI: 'Azure OpenAI',
  BEDROCK: 'Amazon Bedrock',
  VERTEX_AI: 'Google Vertex AI',
  OLLAMA: 'OpenAI-compatible',
  OPENAI_COMPATIBLE: 'OpenAI-compatible'
};

/**
 * Every model the project can point a fallback / embedding select at. Built from the real
 * `GET /projects/{id}/model-connections` (ConnectionView: the connection's own name, each model's
 * stored kind, role and dimensions, plus the connection's last test and per-environment credential
 * status), so labels read "Ollama (local) · llama3.3" rather than a guessed provider label, and the
 * wizard can tell a healthy model from a broken one. Model configs no connection wraps (rare after
 * the V4 migration) are appended with the old name-based guesses.
 */
export async function getModelConfigOptions(projectId: string): Promise<ModelConfigOption[]> {
  const [views, configs] = await Promise.all([
    call<RealModelConnectionView[]>(api.GET('/api/v1/projects/{projectId}/model-connections', { params: { path: { projectId } } })),
    getModelConfigs(projectId)
  ]);
  const out: ModelConfigOption[] = [];
  const covered = new Set<string>();
  for (const v of views ?? []) {
    const credentialProblem = (v.environments ?? []).some((e) => e.enabled && (e.problem || e.credentialStatus !== 'OK'));
    const lastTestStatus = v.lastTest?.status ?? null;
    const healthy = lastTestStatus === 'PASSED' && !credentialProblem;
    for (const m of v.models ?? []) {
      if (!m.modelConfigId || m.enabled === false) continue;
      covered.add(m.modelConfigId);
      const embedding = m.kind === 'EMBEDDING';
      out.push({
        modelConfigId: m.modelConfigId,
        provider: v.provider,
        connectionName: v.name,
        modelId: m.id,
        kind: embedding ? 'EMBEDDING' : 'CHAT',
        dimensions: embedding ? (m.dimensions ?? EMBEDDING_DIMS[m.id] ?? null) : null,
        connectionId: v.id,
        role: (m.role as ModelSelection['role']) ?? null,
        healthy,
        lastTestStatus,
        credentialProblem
      });
    }
  }
  for (const c of configs) {
    if (covered.has(c.id)) continue;
    const embedding = /embed/i.test(c.modelName);
    out.push({
      modelConfigId: c.id,
      provider: c.provider,
      connectionName: PROVIDER_NAMES[c.provider] ?? c.provider,
      modelId: c.modelName,
      kind: embedding ? 'EMBEDDING' : 'CHAT',
      dimensions: embedding ? (EMBEDDING_DIMS[c.modelName] ?? null) : null,
      connectionId: null,
      role: null,
      healthy: false
    });
  }
  return out;
}

export interface KnowledgeBaseOption {
  id: string;
  name: string;
  environmentId: string;
  envName: string;
  docCount: number;
  /** Current vector database connection id (null = built-in pgvector). */
  vectorDatabaseId: string | null;
  /** "Postgres pgvector (built-in)" for built-in (KB DTO `vectorDatabaseName`). */
  vectorDatabaseName: string | null;
}

export async function getKnowledgeBaseOptions(projectId: string): Promise<KnowledgeBaseOption[]> {
  const envs = await getEnvironments(projectId);
  const out = await Promise.all(
    envs.map(async (e) => {
      try {
        // Read-only: an environment without a knowledge base is simply skipped (null), never created.
        const kb = await getEnvironmentKnowledgeBase(e.id);
        if (!kb) return null;
        return {
          id: kb.id,
          name: kb.slug,
          environmentId: e.id,
          envName: e.name,
          docCount: kb.sources?.length ?? 0,
          vectorDatabaseId: (kb as unknown as { vectorDatabaseId?: string | null }).vectorDatabaseId ?? null,
          vectorDatabaseName: (kb as unknown as { vectorDatabaseName?: string | null }).vectorDatabaseName ?? null
        } satisfies KnowledgeBaseOption;
      } catch {
        return null;
      }
    })
  );
  return out.filter((x): x is KnowledgeBaseOption => x !== null);
}

/** An environment secret usable as `credentialRef` (`secrets.NAME`), with where it's defined. */
export interface SecretOption {
  name: string;
  ref: string;
  environmentIds: string[];
}

export async function getSecretOptions(projectId: string): Promise<SecretOption[]> {
  const envs = await getEnvironments(projectId);
  const byName = new Map<string, Set<string>>();
  await Promise.all(
    envs.map(async (e) => {
      try {
        const vars = await getEnvironmentVariables(e.id);
        for (const v of vars) {
          if (!v.isSecret) continue;
          if (!byName.has(v.key)) byName.set(v.key, new Set());
          byName.get(v.key)!.add(e.id);
        }
      } catch {
        // an environment we can't read just contributes nothing
      }
    })
  );
  return [...byName.entries()]
    .map(([name, ids]) => ({ name, ref: `secrets.${name}`, environmentIds: [...ids] }))
    .toSorted((a, b) => a.name.localeCompare(b.name));
}

// ---- provider connection-field schema ----------------------------------------------------------

interface RealFieldSpec {
  key: string;
  label: string;
  type: string;
  required: boolean;
  placeholder?: string | null;
  help?: string | null;
  options?: (string | { value: string; label: string })[] | null;
}

/**
 * The Credentials / Connection step's field schema for any provider, from the backend:
 * `GET /model-connections/catalog/{p}/fields`, `GET /rerankers/catalog/{p}/fields`,
 * `GET /projects/{id}/vector-databases/catalog/{p}/fields`. The backend lists the key itself as a
 * `credentialRef` field — it's split out here (→ `needsKey` / `keyRequired` / `keyLabel`) because the
 * wizards render it with the shared secret picker. Falls back to `provider-fields.ts` on error.
 */
export async function getProviderSchema(projectId: string, type: ConnectionType, provider: string): Promise<ProviderFieldSchema> {
  const fb = fallbackProviderFields(type, provider);
  let raw: RealFieldSpec[];
  try {
    raw =
      type === 'LANGUAGE_MODEL'
        ? await call(api.GET('/api/v1/model-connections/catalog/{provider}/fields', { params: { path: { provider } } }))
        : type === 'RERANKER'
          ? await call(api.GET('/api/v1/rerankers/catalog/{provider}/fields', { params: { path: { provider } } }))
          : await call(
              api.GET('/api/v1/projects/{projectId}/vector-databases/catalog/{provider}/fields', {
                params: { path: { projectId, provider } }
              })
            );
  } catch {
    return fb;
  }
  const key = raw.find((f) => f.key === 'credentialRef');
  const fields: VectorDbField[] = raw
    .filter((f) => f.key !== 'credentialRef')
    .map((f) => ({
      key: f.key,
      label: f.label,
      type: (['text', 'url', 'select', 'number'].includes(f.type) ? f.type : 'text') as VectorDbField['type'],
      required: f.required,
      placeholder: f.placeholder ?? null,
      help: f.help ?? null,
      options: f.options?.map((o) => (typeof o === 'string' ? { value: o, label: o } : o)) ?? null
    }));
  const suggested = key?.placeholder?.startsWith('secrets.') && key.placeholder !== 'secrets.MY_KEY' ? key.placeholder.slice(8) : null;
  return {
    needsKey: !!key,
    keyRequired: key?.required ?? false,
    keyLabel: key?.label ?? null,
    keyHelp: key?.help ?? null,
    suggestedSecretName: suggested ?? fb.suggestedSecretName,
    fields
  };
}
