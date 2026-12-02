'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Endpoints:
// (`GET/POST /environments/{envId}/tools`, `GET /environments/{envId}/tools/{toolId}`,
// `PUT .../tools/{toolId}/changes`).
//
// The two write endpoints (`create`, `proposeChange`) are git-backed change proposals — the
// checked-in OpenAPI snapshot only documents a bare `200` success shape because springdoc can't
// see the sealed `ChangeProposalResult` variants the real Java code actually returns (200 direct
// commit / 202 pull-request / 409 stale-base — see
// `backend/platform-api/.../ChangeProposalResponses.java`). `ToolChangeResult` below and
// `isStaleBaseError` are hand-authored from that Java source, same treatment `types/platform.ts`
// already gives merge/test-connection's equally-opaque responses.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  StaleBaseError,
  SyncStatus,
  Tool,
  ToolKind,
  ToolParamBinding,
  ToolTestRunRequest,
  ToolTestRunResult
} from '@/types/platform';

export async function getTools(envId: string): Promise<Tool[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/tools', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as Tool[];
}

export async function getTool(envId: string, toolId: string): Promise<Tool> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/tools/{toolId}', {
    params: { path: { envId, toolId } }
  });
  if (error) throw error;
  return data as Tool;
}

/** Success body of `POST .../tools` and `PUT .../tools/{toolId}/changes` — see header comment. */
export interface ToolChangeResult {
  syncStatus: SyncStatus;
  sourceCommitSha?: string;
  sourceBlobSha?: string;
  pendingPrUrl?: string;
  prNumber?: number;
  branchName?: string;
  /** Only present on create (`POST .../tools`). */
  id?: string;
}

export interface CreateToolInput {
  /** used only to derive the new tool's slug — not stored as a separate field */
  name: string;
  description: string;
  kind: ToolKind;
  jsonSchema: Record<string, unknown>;
  implementationBinding?: Record<string, unknown>;
  /** Spec'd ahead of the generated spec — see `Tool.paramBindings`'s header comment in `types/platform.ts`. */
  paramBindings?: Record<string, ToolParamBinding>;
  /** Spec'd ahead of the generated spec — see `Tool.triggerGuidance`'s header comment in `types/platform.ts`. */
  triggerGuidance?: string | null;
}

export async function createTool(envId: string, input: CreateToolInput): Promise<ToolChangeResult> {
  const { data, error } = await platformApi.POST('/api/v1/environments/{envId}/tools', {
    params: { path: { envId } },
    // eslint-disable-next-line @typescript-eslint/no-explicit-any -- `jsonSchema` is a real
    // free-form `Record<string, unknown>`; the generated request type over-narrows the OpenAPI
    // doc's `additionalProperties: {type: object}` (same treatment as
    // `../model-configs/api/service.ts`'s `params`).
    body: input as any
  });
  if (error) throw error;
  return data as unknown as ToolChangeResult;
}

export interface SaveToolInput {
  description: string;
  kind: ToolKind;
  jsonSchema: Record<string, unknown>;
  implementationBinding?: Record<string, unknown>;
  /** Spec'd ahead of the generated spec — see `Tool.paramBindings`'s header comment in `types/platform.ts`. */
  paramBindings?: Record<string, ToolParamBinding>;
  /** Spec'd ahead of the generated spec — see `Tool.triggerGuidance`'s header comment in `types/platform.ts`. */
  triggerGuidance?: string | null;
  /**
   * Despite the wire field's name, this must be the tool's **`sourceBlobSha`**, not
   * `sourceCommitSha` — confirmed directly against `GitWriteService.proposeChange`, which compares
   * this value against the git file's actual current blob sha (`command.baseBlobSha()` vs.
   * `currentContentSha`), never a commit sha. Sending `sourceCommitSha` here (as this field's own
   * misleading name suggests, and as this file previously did) makes every edit after the first
   * spuriously 409 forever, since a commit sha can never equal a blob sha. Symptom: saving a
   * freshly-loaded tool with no local changes still conflicted.
   */
  baseCommitSha: string;
}

export async function saveTool(envId: string, toolId: string, input: SaveToolInput): Promise<ToolChangeResult> {
  const { data, error } = await platformApi.PUT('/api/v1/environments/{envId}/tools/{toolId}/changes', {
    params: { path: { envId, toolId } },
    // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see `createTool` above.
    body: input as any
  });
  if (error) throw error;
  return data as unknown as ToolChangeResult;
}

/**
 * Deletes the tool — a real git commit removing `tools/<slug>/tool.yaml` (direct commit or, in a
 * protected environment, a pull request proposing the removal), then the Postgres row. Mirrors
 * `agents/api/service.ts`'s `deleteAgent` one level up (same `ChangeProposalResponses`-shaped
 * 200/202/409 mapping), but kept in this file's own established style rather than that file's
 * thrown-`StaleBaseConflictError` class: this area's convention (`saveTool` above) is to let a 409
 * body surface as-is and let the call site narrow it with `isStaleBaseError` below, so this does the
 * same rather than introducing a second stale-base error shape into one area. Not in the checked-in
 * OpenAPI snapshot yet, same `platformApi.DELETE` `as any` cast treatment `deleteAgent` documents
 * for its own not-yet-generated path.
 */
export async function deleteTool(envId: string, toolId: string): Promise<void> {
  const del = platformApi.DELETE as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- DELETE not in the generated spec yet for this path
  const { error } = await del('/api/v1/environments/{envId}/tools/{toolId}', {
    params: { path: { envId, toolId } }
  });
  if (error) throw error;
}

/** One hop in an Oracle→...→holder-agent path — see `ToolReachability`'s doc comment. */
export interface ToolReachabilityRef {
  id: string;
  name: string;
  slug: string;
}

/** One agent (reachable from Oracle) currently holding a grant on this tool, plus its own Oracle path. */
export interface ToolReachableVia {
  agent: ToolReachabilityRef;
  path: ToolReachabilityRef[];
}

/**
 * The delete safety check, tool side (`GET .../tools/{toolId}/reachability`) — mirrors
 * `agents/api/service.ts`'s `AgentReachability`/`getAgentReachability`, but a tool can be granted to
 * more than one agent, so this is a list: one entry per currently-reachable-from-Oracle agent
 * holding a grant on this tool, each with that agent's own shortest Oracle path. An agent holding a
 * grant but not itself reachable from Oracle (e.g. orphaned) is excluded server-side — see
 * `AgentReachabilityQueryService.getToolReachability`'s javadoc. Empty `reachableVia` = safe to
 * delete. Same blocking-gate treatment as the agent side: `tool-editor/delete-tool-dialog.tsx`
 * disables the delete action while this list is non-empty, not just warns.
 */
export interface ToolReachability {
  reachableVia: ToolReachableVia[];
}

export async function getToolReachability(envId: string, toolId: string): Promise<ToolReachability> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/environments/{envId}/tools/{toolId}/reachability', {
    params: { path: { envId, toolId } }
  });
  if (error) throw error;
  return data as ToolReachability;
}

/**
 * Narrows a thrown error to the 409 `{errorCode:"STALE_BASE", currentHeadSha, yourBaseSha}` body.
 * The generated
 * client can't type this narrowing itself (no 409 response documented in the spec, see header
 * comment), so this is a runtime shape check against the thrown `error` value, not a generated
 * type guard.
 */
export function isStaleBaseError(error: unknown): error is StaleBaseError {
  return (
    typeof error === 'object' &&
    error !== null &&
    'errorCode' in error &&
    (error as { errorCode?: unknown }).errorCode === 'STALE_BASE'
  );
}

/**
 * `POST /api/v1/tools/test-run` — runs the *in-progress, possibly-unsaved* tool definition against
 * a test `input` payload. Not in the generated OpenAPI spec yet (see `ToolTestRunRequest`'s header
 * comment in `types/platform.ts`), so this hand-writes the call against `platformApi`'s underlying
 * fetch wrapper's path escape hatch — swap for a real `platformApi.POST('/api/v1/tools/test-run', ...)`
 * call once `bun run api:codegen` picks up the endpoint.
 */
export async function testRunTool(input: ToolTestRunRequest): Promise<ToolTestRunResult> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- endpoint not in the generated
  // spec yet, see this function's header comment; `POST` itself is cast since the generated
  // `paths` type has no key for this route at all yet.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/tools/test-run', { body: input });
  if (error) throw error;
  return data as unknown as ToolTestRunResult;
}
