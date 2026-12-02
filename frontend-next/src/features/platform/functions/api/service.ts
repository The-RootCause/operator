'use client';

// Functions — real backend calls via the typed `platformApi` client. Contract: `docs/functions.md`
// (API + DTOs). None of these paths are in the checked-in OpenAPI snapshot yet (built in parallel
// with the backend), so every call goes through the same `as any` escape hatch
// `conversations/api/service.ts` uses for its own not-yet-generated endpoints.
//
//   GET    /environments/{envId}/functions                      FunctionSummary[]
//   GET    /environments/{envId}/functions/{functionId}         FunctionDto
//   POST   /environments/{envId}/functions                      { definition, testRunId }            → change result
//   PUT    /environments/{envId}/functions/{functionId}/changes { definition, baseCommitSha, testRunId } → change result
//   DELETE /environments/{envId}/functions/{functionId}         change result
//   POST   /environments/{envId}/functions/validate             { definition } → { valid, errors[] }
//   POST   /environments/{envId}/functions/test                 FunctionTestRequest → FunctionRunDto (+ testRunId)
//   POST   /environments/{envId}/functions/{functionId}/runs    { transcriptId?, params?, wait? } → FunctionRunDto
//   GET    /environments/{envId}/functions/{functionId}/runs    ?limit=&before= → FunctionRunSummary[]
//   GET    /function-runs/{runId}                               FunctionRunDto
//   GET    /conversations/{id}/function-runs                    FunctionRunSummary[]
//   POST   /conversations/{id}/end                              ends the transcript (fires transcript.ended)
//
// Create/change need a `testRunId` from `/functions/test` for the same definition (409
// `test_required` otherwise — narrow with `connections/types.ts`'s `isTestRequiredError`); a stale
// base is the usual 409 `STALE_BASE` (`tools/api/service.ts`'s `isStaleBaseError`).

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  FunctionChangeResult,
  FunctionDefinition,
  FunctionDto,
  FunctionRunDto,
  FunctionRunRequest,
  FunctionRunSummary,
  FunctionSummary,
  FunctionTestRequest,
  FunctionValidationResult
} from '@/types/platform';

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoints not in the generated spec yet, see header */
const GET = platformApi.GET as any;
const POST = platformApi.POST as any;
const PUT = platformApi.PUT as any;
const DELETE = platformApi.DELETE as any;
/* eslint-enable @typescript-eslint/no-explicit-any */

export async function getFunctions(envId: string): Promise<FunctionSummary[]> {
  const { data, error } = await GET('/api/v1/environments/{envId}/functions', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as FunctionSummary[];
}

export async function getFunction(envId: string, functionId: string): Promise<FunctionDto> {
  const { data, error } = await GET('/api/v1/environments/{envId}/functions/{functionId}', {
    params: { path: { envId, functionId } }
  });
  if (error) throw error;
  return data as FunctionDto;
}

export interface CreateFunctionInput {
  definition: FunctionDefinition;
  testRunId: string;
}

export async function createFunction(
  envId: string,
  input: CreateFunctionInput
): Promise<FunctionChangeResult> {
  const { data, error } = await POST('/api/v1/environments/{envId}/functions', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return (data ?? {}) as FunctionChangeResult;
}

export interface SaveFunctionInput {
  definition: FunctionDefinition;
  /**
   * Optimistic-concurrency base. Sent as the function's `sourceBlobSha` (falling back to
   * `sourceCommitSha`) — the same convention `tools/api/service.ts`'s `SaveToolInput.baseCommitSha`
   * documents (the git write path compares it against the file's blob sha).
   */
  baseCommitSha?: string;
  testRunId: string;
}

export async function saveFunction(
  envId: string,
  functionId: string,
  input: SaveFunctionInput
): Promise<FunctionChangeResult> {
  const { data, error } = await PUT('/api/v1/environments/{envId}/functions/{functionId}/changes', {
    params: { path: { envId, functionId } },
    body: input
  });
  if (error) throw error;
  return (data ?? {}) as FunctionChangeResult;
}

export async function deleteFunction(
  envId: string,
  functionId: string
): Promise<FunctionChangeResult> {
  const { data, error } = await DELETE('/api/v1/environments/{envId}/functions/{functionId}', {
    params: { path: { envId, functionId } }
  });
  if (error) throw error;
  return (data ?? {}) as FunctionChangeResult;
}

export async function validateFunction(
  envId: string,
  definition: FunctionDefinition
): Promise<FunctionValidationResult> {
  const { data, error } = await POST('/api/v1/environments/{envId}/functions/validate', {
    params: { path: { envId } },
    body: { definition }
  });
  if (error) throw error;
  const result = (data ?? {}) as Partial<FunctionValidationResult>;
  return { valid: !!result.valid, errors: result.errors ?? [] };
}

export async function testFunction(
  envId: string,
  request: FunctionTestRequest
): Promise<FunctionRunDto> {
  const { data, error } = await POST('/api/v1/environments/{envId}/functions/test', {
    params: { path: { envId } },
    body: request
  });
  if (error) throw error;
  return data as FunctionRunDto;
}

export async function runFunction(
  envId: string,
  functionId: string,
  request: FunctionRunRequest
): Promise<FunctionRunDto> {
  const { data, error } = await POST('/api/v1/environments/{envId}/functions/{functionId}/runs', {
    params: { path: { envId, functionId } },
    body: { wait: true, ...request }
  });
  if (error) throw error;
  return data as FunctionRunDto;
}

export async function getFunctionRuns(
  envId: string,
  functionId: string,
  opts: { limit?: number; before?: string } = {}
): Promise<FunctionRunSummary[]> {
  const { data, error } = await GET('/api/v1/environments/{envId}/functions/{functionId}/runs', {
    params: { path: { envId, functionId }, query: { limit: opts.limit, before: opts.before } }
  });
  if (error) throw error;
  return (data ?? []) as FunctionRunSummary[];
}

export async function getFunctionRun(runId: string): Promise<FunctionRunDto> {
  const { data, error } = await GET('/api/v1/function-runs/{runId}', {
    params: { path: { runId } }
  });
  if (error) throw error;
  return data as FunctionRunDto;
}

export async function getConversationFunctionRuns(
  conversationId: string
): Promise<FunctionRunSummary[]> {
  const { data, error } = await GET('/api/v1/conversations/{id}/function-runs', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  return (data ?? []) as FunctionRunSummary[];
}

export async function endConversation(conversationId: string): Promise<void> {
  const { error } = await POST('/api/v1/conversations/{id}/end', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
}
