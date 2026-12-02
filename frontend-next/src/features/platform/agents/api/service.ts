'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `../../orgs/api/service.ts`'s comment for why.
// Endpoints: (`GET/POST /environments/{envId}/agents`,
// `GET /environments/{envId}/agents/{agentId}`, `PUT .../agents/{agentId}/changes`).
//
// This used to also carry its own env-scoped model-configs list call (`getEnvironmentModelConfigs`)
// for the model picker, back when `features/platform/model-configs/` didn't exist as its own module
// yet. That module is real now (project-scoped, per the backend's move off environment-scoping) —
// callers use `modelConfigsQueryOptions(projectId)` from `features/platform/model-configs/api/
// queries.ts` directly instead of a duplicate defined here.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  Agent,
  AgentRuntimeOptions,
  LlmModelConfig,
  ToolGrantSummary,
  ToolGrantWriteRequest
} from '@/types/platform';

/**
 * The project's model configs an agent can chat with — `GET .../model-configs?purpose=chat`
 * (`ModelConfigController.list`), which drops embedding-only configs (`model_configs.kind =
 * EMBEDDING`, or an embedding model id when `kind` is unset). The agent model pickers used to
 * list every config, so `text-embedding-3-small` / `nomic-embed-text` were selectable and broke chat.
 * The backend also rejects such a choice on save, so this is the UX half, not the only guard.
 */
export async function getAgentModelOptions(projectId: string): Promise<LlmModelConfig[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- `purpose` query param not in the generated spec yet
  const { data, error } = await get('/api/v1/projects/{projectId}/model-configs', {
    params: { path: { projectId }, query: { purpose: 'chat' } }
  });
  if (error) throw error;
  return (data ?? []) as LlmModelConfig[];
}

export async function getAgents(envId: string): Promise<Agent[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/agents', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as Agent[];
}

export async function getAgent(envId: string, agentId: string): Promise<Agent> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/agents/{agentId}', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return data as Agent;
}

export interface CreateAgentInput {
  name: string;
  description?: string;
  instructionsText: string;
  /** a `LlmModelConfig.id` in this environment */
  modelConfigId: string;
  sharedInstructionsText?: string;
  guardrailsText?: string;
  /** omitted = none; see `AgentRuntimeOptions` */
  runtime?: AgentRuntimeOptions | null;
}

/**
 * `POST .../agents` body — hand-written mirror of the Java `AgentController.NewAgentRequest` record
 * until the OpenAPI snapshot is regenerated (it predates the routing fields). Every generated field
 * is optional, so a value of this (wider) type is accepted by the typed client without a cast.
 */
/** A body whose `runtime` (JsonNode) the generated spec can't describe: `runtime` typed loosely. */
type JsonNodeBody<T extends { runtime?: unknown }> = Omit<T, 'runtime'> & { runtime?: Record<string, never> };

export interface AgentCreateRequest {
  name: string;
  description?: string;
  instructionsText: string;
  modelConfigRef: string;
  toolRefs?: string[];
  knowledgeBaseRefs?: string[];
  sharedInstructionsText?: string;
  guardrailsText?: string;
  runtime?: AgentRuntimeOptions | null;
}

/**
 * `PUT .../agents/{agentId}/changes` body — mirror of the Java `AgentController.AgentChangeRequest`.
 * Routing fields: absent keeps the stored value; `''` clears a text; `null`/`{}` clears `runtime`.
 */
export interface AgentChangeRequest {
  name: string;
  description?: string;
  instructionsText: string;
  modelConfigRef: string;
  toolRefs?: string[];
  knowledgeBaseRefs?: string[];
  baseCommitSha: string;
  sharedInstructionsText?: string;
  guardrailsText?: string;
  runtime?: AgentRuntimeOptions | null;
}

export interface CreatedAgent {
  id: string;
}

export async function createAgent(envId: string, input: CreateAgentInput): Promise<CreatedAgent> {
  const body: AgentCreateRequest = {
    name: input.name,
    description: input.description,
    instructionsText: input.instructionsText,
    modelConfigRef: input.modelConfigId,
    ...routingBody(input)
  };
  const { data, error } = await platformApi.POST('/api/v1/environments/{envId}/agents', {
    params: { path: { envId } },
    // springdoc types `runtime` (a Jackson JsonNode) as an empty object; the hand-typed body above is
    // the real contract (AgentController.AgentCreateRequest + AgentRuntimeOptions).
    body: body as JsonNodeBody<typeof body>
  });
  if (error) throw error;
  // The real response (`ChangeProposalResponses.toCreateResponseEntity`) is an untyped
  // `Map<String,Object>` per springdoc — always carries `id` (the new agent's uuid) on success,
  // plus `syncStatus`/`sourceCommitSha` or `pendingPrUrl` depending on the environment's write mode.
  return data as unknown as CreatedAgent;
}

export interface UpdateAgentInput {
  name: string;
  description?: string;
  instructionsText: string;
  /** a `LlmModelConfig.id` in this environment */
  modelConfigId: string;
  /** the sourceCommitSha the form was loaded against — the stale-base optimistic-concurrency check */
  baseCommitSha: string;
  /** `undefined` keeps the current value, `''` clears it */
  sharedInstructionsText?: string;
  /** `undefined` keeps the current value, `''` clears it */
  guardrailsText?: string;
  /** `undefined` keeps the current runtime options, `null`/`{}` clears them */
  runtime?: AgentRuntimeOptions | null;
}

/**
 * Only the routing keys the caller set: the backend treats an absent `runtime` / shared text as
 * "keep", so an edit that didn't touch them never rewrites them.
 */
type RoutingFields = Pick<AgentChangeRequest, 'sharedInstructionsText' | 'guardrailsText' | 'runtime'>;

function routingBody(input: RoutingFields): RoutingFields {
  const body: RoutingFields = {};
  if (input.sharedInstructionsText !== undefined) body.sharedInstructionsText = input.sharedInstructionsText;
  if (input.guardrailsText !== undefined) body.guardrailsText = input.guardrailsText;
  if (input.runtime !== undefined) body.runtime = input.runtime;
  return body;
}

/**
 * Thrown by `updateAgent` on a 409 — someone else's edit landed on the environment's branch while
 * this form was open (`ChangeProposalResponses`' `STALE_BASE` shape). Adapted for the typed
 * client (whose `error` value on a non-2xx response is just the parsed body, not an `ApiError` instance).
 */
export class StaleBaseConflictError extends Error {
  constructor(
    public currentHeadSha: string,
    public yourBaseSha: string
  ) {
    super('Agent has changed since it was loaded');
    this.name = 'StaleBaseConflictError';
  }
}

/**
 * The delete precheck (`GET .../agents/{agentId}/conversation-count`) — how many conversations
 * deleting this agent would cascade-delete (DB-level `ON DELETE CASCADE`, see
 * `AgentController.conversationCount`'s javadoc). Not in the checked-in OpenAPI snapshot yet (a
 * concurrent backend pass landed this endpoint alongside delete itself), same `platformApi.GET`
 * `as any` cast treatment `knowledge-bases/api/service.ts` already documents for its own
 * not-yet-generated endpoints.
 */
export async function getAgentConversationCount(envId: string, agentId: string): Promise<number> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get(
    '/api/v1/environments/{envId}/agents/{agentId}/conversation-count',
    {
      params: { path: { envId, agentId } }
    }
  );
  if (error) throw error;
  return (data as { conversationCount: number }).conversationCount;
}

/** One hop in an Oracle→...→target path — see `AgentReachability`'s doc comment. */
export interface AgentReachabilityRef {
  id: string;
  name: string;
  slug: string;
}

/**
 * The delete safety check (`GET .../agents/{agentId}/reachability`) — is this agent still
 * reachable from Oracle (this environment's designated main agent) through the live
 * `agent_subagent_edges` delegation graph? `path` is the shortest Oracle→...→this-agent chain when
 * `reachable` is `true` (Oracle itself included as the first element), `null` when `false`. Backed
 * by `AgentReachabilityQueryService`'s shared BFS (see its javadoc) — this is a **blocking** gate,
 * not an informational one like `getAgentConversationCount` above: `agent-form.tsx`'s Remove dialog
 * disables the actual delete action while `reachable` is `true`, rather than just warning and
 * allowing it through. Not in the checked-in OpenAPI snapshot yet, same `platformApi.GET` `as any`
 * cast treatment as `getAgentConversationCount` above.
 */
export interface AgentReachability {
  reachable: boolean;
  path: AgentReachabilityRef[] | null;
}

export async function getAgentReachability(
  envId: string,
  agentId: string
): Promise<AgentReachability> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/environments/{envId}/agents/{agentId}/reachability', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return data as AgentReachability;
}

/**
 * Deletes the agent — a real git commit removing `agents/<slug>/agent.yaml` (direct commit or, in a
 * protected environment, a pull request proposing the removal), then the Postgres row (deleted
 * immediately either way, even for a pending PR — see `GitChangeProposalService.deleteAgent`'s
 * javadoc). No request body: unlike `updateAgent`, the stale-base compare-and-swap is against the
 * server's own currently-stored `sourceBlobSha`, not a client-supplied one. Same three-way
 * `ChangeProposalResponses.toResponseEntity` mapping as `updateAgent` (200/202 success, 409
 * `STALE_BASE`) plus a 400 (`IllegalArgumentException` → `GlobalExceptionHandler`) if `agentId` is
 * this environment's main (Oracle) agent — the frontend never sends this call for Oracle (see
 * `agent-form.tsx`'s `isMainAgent` check), so that 400 is a defensive-only case here, not a path the
 * UI needs to render specially. `DELETE .../agents/{agentId}` isn't in the checked-in OpenAPI
 * snapshot yet (the path only declares `get` there), same `as any` cast treatment as
 * `getAgentConversationCount` above.
 */
export async function deleteAgent(envId: string, agentId: string): Promise<void> {
  const del = platformApi.DELETE as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- DELETE not in the generated spec yet for this path
  const { error, response } = await del('/api/v1/environments/{envId}/agents/{agentId}', {
    params: { path: { envId, agentId } }
  });
  if (error) {
    const status = (response as unknown as Response).status;
    const body = error as Partial<{
      errorCode: string;
      currentHeadSha: string;
      yourBaseSha: string;
    }>;
    if (status === 409 && body?.errorCode === 'STALE_BASE') {
      throw new StaleBaseConflictError(body.currentHeadSha ?? '', body.yourBaseSha ?? '');
    }
    throw error;
  }
}

export async function updateAgent(
  envId: string,
  agentId: string,
  input: UpdateAgentInput
): Promise<void> {
  const body: AgentChangeRequest = {
    name: input.name,
    description: input.description,
    instructionsText: input.instructionsText,
    modelConfigRef: input.modelConfigId,
    baseCommitSha: input.baseCommitSha,
    ...routingBody(input)
  };
  const { error, response } = await platformApi.PUT(
    '/api/v1/environments/{envId}/agents/{agentId}/changes',
    {
      params: { path: { envId, agentId } },
      body: body as JsonNodeBody<typeof body>
    }
  );
  if (error) {
    const status = (response as unknown as Response).status;
    const body = error as Partial<{
      errorCode: string;
      currentHeadSha: string;
      yourBaseSha: string;
    }>;
    if (status === 409 && body?.errorCode === 'STALE_BASE') {
      throw new StaleBaseConflictError(body.currentHeadSha ?? '', body.yourBaseSha ?? '');
    }
    throw error;
  }
}

// ---- Tool grants (`agent_tool_grants`) -----------------------------------
//
// Direct Postgres CRUD, not a git-backed change proposal — see
// `backend/.../AgentToolGrantService`'s javadoc: `agent_tool_grants` carries none of the
// git-sync columns the actually-git-tracked tables do, and nothing in the git-sync path
// materializes `agent.yaml`'s `tools:` list into it either, so this REST surface is the only real
// write path for tool grants today — same treatment `agent_subagent_edges` gets from
// `subagents/api/service.ts`, just keyed by whichever agent the grants belong to (works the same
// whether that agent is being edited directly or is a subagent viewed from its parent's page).

export async function getAgentToolGrants(
  envId: string,
  agentId: string
): Promise<ToolGrantSummary[]> {
  const { data, error } = await platformApi.GET(
    '/api/v1/environments/{envId}/agents/{agentId}/tool-grants',
    {
      params: { path: { envId, agentId } }
    }
  );
  if (error) throw error;
  return (data ?? []) as ToolGrantSummary[];
}

export async function getAgentToolGrantCandidates(
  envId: string,
  agentId: string
): Promise<ToolGrantSummary[]> {
  const { data, error } = await platformApi.GET(
    '/api/v1/environments/{envId}/agents/{agentId}/tool-grant-candidates',
    {
      params: { path: { envId, agentId } }
    }
  );
  if (error) throw error;
  return (data ?? []) as ToolGrantSummary[];
}

/**
 * Full replace — the whole granted-tool set (each with its own optional per-grant constraints),
 * not an incremental add/remove. Matches the real `ReplaceToolGrantsRequest`/`ToolGrantRequest`
 * shape (`grants: [{toolId, constraints}]`) — a richer replacement for the old bare `toolIds:
 * string[]` body, now that grants carry a description override and per-parameter bindings.
 *
 * `constraints` is a free-form `JsonNode` in the generated schema (springdoc can't see into it),
 * which openapi-typescript resolves to an unusable `{} & {[x: string]: undefined}` — the real
 * `{descriptionOverride, paramBindings}` shape (or `null`) doesn't structurally satisfy that, so
 * the body is cast through `as any` before the call, same treatment `tools/api/service.ts` already
 * uses for its own opaque-JSON request bodies.
 */
export async function replaceAgentToolGrants(
  envId: string,
  agentId: string,
  grants: ToolGrantWriteRequest[]
): Promise<ToolGrantSummary[]> {
  const { data, error } = await platformApi.PUT(
    '/api/v1/environments/{envId}/agents/{agentId}/tool-grants',
    {
      params: { path: { envId, agentId } },
      body: { grants } as any // eslint-disable-line @typescript-eslint/no-explicit-any -- see comment above
    }
  );
  if (error) throw error;
  return (data ?? []) as ToolGrantSummary[];
}

// ---- Knowledge base links (`agent_knowledge_base_links`) -----------------
//
// Direct Postgres CRUD, same replace-the-full-set pattern as the tool-grants section above — see
// `backend/platform-application/.../AgentKnowledgeBaseLinkService`'s javadoc: this is the real
// (previously-missing) write path for `agent_knowledge_base_links`, mirroring
// `AgentToolGrantService` field-for-field. None of these three endpoints are in the checked-in
// OpenAPI snapshot yet (a concurrent backend pass landed `AgentKnowledgeBaseLinkController` after
// the snapshot was last captured), so every call here goes through the same `platformApi.GET`/`PUT`
// `as any` cast treatment `knowledge-bases/api/service.ts` already documents for its own
// not-yet-generated endpoints. Re-run `bun run api:codegen` against a live backend to pick these up
// for real, then drop the casts.

/**
 * One agent↔knowledge-base link. `retrievalConfig` is always a real (possibly empty) JSON object on
 * the wire, never `null` — see `AgentKnowledgeBaseLinkService.KnowledgeBaseLinkSummary`'s
 * javadoc — but this UI never edits it yet (always sends `null` on write, which the backend then
 * reports back as `{}`), so it's typed here as opaque `unknown` rather than modeled field-by-field.
 */
export interface KnowledgeBaseLinkSummary {
  id: string;
  slug: string;
  retrievalConfig: unknown;
  /**
   * Per-agent retrieval override (`agent_knowledge_base_links.retrieval_override`, Postgres-only):
   * `{topK?, rerankerId? (uuid | "none"), rerankKeepTop?, minRelevance?, weakHitThreshold?}`; null/absent = inherit the
   * KB's settings. Override beats KB (docs/retrieval.md).
   */
  retrievalOverride?: KbRetrievalOverride | null;
}

export interface KbRetrievalOverride {
  topK?: number;
  rerankerId?: string;
  rerankKeepTop?: number;
  minRelevance?: number;
  weakHitThreshold?: number;
}

/** Drops unset keys; null when nothing is left (= inherit everything). */
export function compactRetrievalOverride(override: KbRetrievalOverride | null | undefined): KbRetrievalOverride | null {
  if (!override) return null;
  const out: KbRetrievalOverride = {};
  if (typeof override.topK === 'number') out.topK = override.topK;
  if (override.rerankerId) out.rerankerId = override.rerankerId;
  if (typeof override.rerankKeepTop === 'number') out.rerankKeepTop = override.rerankKeepTop;
  if (typeof override.minRelevance === 'number') out.minRelevance = override.minRelevance;
  if (typeof override.weakHitThreshold === 'number') out.weakHitThreshold = override.weakHitThreshold;
  return Object.keys(out).length > 0 ? out : null;
}

export async function getAgentKnowledgeBaseLinks(
  envId: string,
  agentId: string
): Promise<KnowledgeBaseLinkSummary[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get(
    '/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-links',
    {
      params: { path: { envId, agentId } }
    }
  );
  if (error) throw error;
  return (data ?? []) as KnowledgeBaseLinkSummary[];
}

/** Knowledge bases in this agent's own environment not yet linked to it — addable candidates. */
export async function getAgentKnowledgeBaseLinkCandidates(
  envId: string,
  agentId: string
): Promise<KnowledgeBaseLinkSummary[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get(
    '/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-link-candidates',
    {
      params: { path: { envId, agentId } }
    }
  );
  if (error) throw error;
  return (data ?? []) as KnowledgeBaseLinkSummary[];
}

export interface KnowledgeBaseLinkWriteRequest {
  knowledgeBaseId: string;
  /** Always `null` for now — no UI yet for editing per-link retrieval config. */
  retrievalConfig: null;
  /** The link's retrieval override; the PUT is a full replace, so send the current one to keep it. */
  retrievalOverride?: KbRetrievalOverride | null;
}

/** Full replace — the whole linked-KB set, mirroring `replaceAgentToolGrants` above. */
export async function replaceAgentKnowledgeBaseLinks(
  envId: string,
  agentId: string,
  links: KnowledgeBaseLinkWriteRequest[]
): Promise<KnowledgeBaseLinkSummary[]> {
  const put = platformApi.PUT as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await put(
    '/api/v1/environments/{envId}/agents/{agentId}/knowledge-base-links',
    {
      params: { path: { envId, agentId } },
      body: { links }
    }
  );
  if (error) throw error;
  return (data ?? []) as KnowledgeBaseLinkSummary[];
}
