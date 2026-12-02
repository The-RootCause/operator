'use client';

// Real backend calls via the typed `openapi-fetch` client — see `@/lib/platform-api/typed-client`.
// `GET/POST/PUT/DELETE /api/v1/environments/{envId}/state-variables` — the declarative registry
// for `conversation_state` keys (see `backend/platform-persistence/CLAUDE.md`'s
// `state_variable_declarations` note and `StateVariableService`'s javadoc for the full
// backend design). Not yet in the generated `paths` type, so — same treatment
// `environment-variables/api/service.ts` already uses for its own not-yet-codegen'd endpoints —
// every call here casts the relevant `platformApi` verb to `any` rather than deriving a path key
// that doesn't exist yet. Swap for real, fully-typed calls once `bun run api:codegen` picks these
// endpoints up.
//
// The read side (`getStateVariables`) also feeds the per-grant tool-param-binding "state" source
// picker (`agents/subagents/components/subagent-detail-view.tsx`), which falls back to plain free
// text if this 404s. Full CRUD backs this feature's own management UI:
// `components/{state-variable-drawer,state-variables-table}.tsx`, rendered as a second section on
// `environment-variables/components/environment-variables-view.tsx`'s page.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { StateShapeSuggestion, StateVariableSummary } from '@/types/platform';

// Writes go through the git change path (the declarations live in `state/variables.yaml`, see
// `docs/environment-declarations.md`): in a protected environment create/update answer 202 with
// `pendingPrUrl` set and delete answers 202 with no body — nothing changes until the PR merges.
export type StateVariableWriteResult = StateVariableSummary & { pendingPrUrl?: string | null };

export async function getStateVariables(envId: string): Promise<StateVariableSummary[]> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const get = platformApi.GET as any;
  const { data, error } = await get('/api/v1/environments/{envId}/state-variables', { params: { path: { envId } } });
  if (error) throw error;
  return (data ?? []) as StateVariableSummary[];
}

export interface StateVariableInput {
  key: string;
  type: string;
  description?: string | null;
  /** Any JSON value, or `null`/omitted for "no default". Parsed client-side from a text field — see `schemas/state-variable.ts`. */
  defaultValue?: unknown;
}

export async function createStateVariable(envId: string, input: StateVariableInput): Promise<StateVariableWriteResult> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/environments/{envId}/state-variables', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return data as StateVariableWriteResult;
}

export async function updateStateVariable(
  envId: string,
  id: string,
  input: StateVariableInput
): Promise<StateVariableWriteResult> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const put = platformApi.PUT as any;
  const { data, error } = await put('/api/v1/environments/{envId}/state-variables/{id}', {
    params: { path: { envId, id } },
    body: input
  });
  if (error) throw error;
  return data as StateVariableWriteResult;
}

/** `proposed`: the removal was proposed as a pull request (202), the declaration still exists. */
export async function deleteStateVariable(envId: string, id: string): Promise<{ proposed: boolean }> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const del = platformApi.DELETE as any;
  const { error, response } = await del('/api/v1/environments/{envId}/state-variables/{id}', {
    params: { path: { envId, id } }
  });
  if (error) throw error;
  return { proposed: (response as Response | undefined)?.status === 202 };
}

// ---- Suggestions detected from observed initial state ------------------------------------------
// `GET .../state-variables/suggestions` (MEMBER+), `POST .../suggestions/{key}/declare` (ADMIN,
// 201 → the new declaration; 400 when the inferred type is ambiguous and no `type` is given),
// `POST .../suggestions/{key}/dismiss` (ADMIN, 204). Same not-yet-codegen'd `any` cast as above.

export async function getStateSuggestions(envId: string): Promise<StateShapeSuggestion[]> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const get = platformApi.GET as any;
  const { data, error } = await get('/api/v1/environments/{envId}/state-variables/suggestions', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as StateShapeSuggestion[];
}

export interface DeclareStateSuggestionInput {
  /** Required when the suggestion's `suggestedType` is `null`. */
  type?: string;
  description?: string;
  defaultValue?: unknown;
}

export async function declareStateSuggestion(
  envId: string,
  key: string,
  input: DeclareStateSuggestionInput = {}
): Promise<StateVariableSummary> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/environments/{envId}/state-variables/suggestions/{key}/declare', {
    params: { path: { envId, key } },
    body: input
  });
  if (error) throw error;
  return data as StateVariableSummary;
}

export async function dismissStateSuggestion(envId: string, key: string): Promise<void> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- see this file's header comment.
  const post = platformApi.POST as any;
  const { error } = await post('/api/v1/environments/{envId}/state-variables/suggestions/{key}/dismiss', {
    params: { path: { envId, key } }
  });
  if (error) throw error;
}
