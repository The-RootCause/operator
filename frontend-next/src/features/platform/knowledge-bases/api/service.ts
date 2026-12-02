'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Structured for the "exactly one knowledge base per
// environment" product direction: reads go through `getEnvironmentKnowledgeBase` (null when the
// environment has none), and the only create is the explicit `createEnvironmentKnowledgeBase`
// (`POST .../knowledge-bases`). A read never creates one.
//
// The write endpoints below are the same "git-backed change proposal" shape `tools/api/service.ts`
// already documents — they're not in the checked-in OpenAPI snapshot, so `platformApi.GET`/
// `POST`/`PUT`/`DELETE` are cast through `as any` for these paths (same treatment
// `tools/api/service.ts` gives `createTool`/`saveTool`, and `testRunTool` gives an endpoint with no
// generated path key at all). Swap for real generated calls once `bun run api:codegen` is re-run
// against a live backend carrying these routes.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  EnvKbTestQueryResult,
  KbSourceBatchResult,
  KbSourceType,
  KbSourceView,
  KbTestQueryResult,
  KnowledgeBaseChangeResult,
  KnowledgeBaseDetail,
  ReindexResult,
  StaleBaseError
} from '@/types/platform';

/**
 * `GET /api/v1/environments/{envId}/knowledge-base` (singular) — the environment's one knowledge
 * base, or `null` when it has none yet (the backend answers 200 with the JSON body `null`, so a
 * KB-less environment logs no 404). Read-only: it never creates a knowledge base. Creating one is
 * the explicit `createEnvironmentKnowledgeBase` below.
 */
export async function getEnvironmentKnowledgeBase(envId: string): Promise<KnowledgeBaseDetail | null> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/knowledge-base', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? null) as KnowledgeBaseDetail | null;
}

/** Name an explicitly created knowledge base gets (slug `knowledge-base`, file `knowledge/knowledge-base/kb.yaml`). */
export const DEFAULT_KNOWLEDGE_BASE_NAME = 'Knowledge Base';

/**
 * `POST /api/v1/environments/{envId}/knowledge-bases` — the explicit create (a `kb.yaml` commit, or
 * a pull request on a protected environment). The backend allows one knowledge base per
 * environment and picks an embedding-capable model config when none is given.
 */
export async function createEnvironmentKnowledgeBase(
  envId: string,
  input: { name?: string; embeddingModelConfigId?: string | null } = {}
): Promise<KnowledgeBaseChangeResult> {
  const { data, error } = await platformApi.POST('/api/v1/environments/{envId}/knowledge-bases', {
    params: { path: { envId } },
    body: {
      name: input.name ?? DEFAULT_KNOWLEDGE_BASE_NAME,
      embeddingModelConfigId: input.embeddingModelConfigId ?? undefined
    }
  });
  if (error) throw error;
  return data as unknown as KnowledgeBaseChangeResult;
}

/**
 * `POST .../reindex` now reports a genuine result — see `types/platform.ts`'s `ReindexResult`
 * header comment (the old `{status:'queued'}` simulated shape is gone).
 */
export async function reindexKnowledgeBase(envId: string, kbId: string): Promise<ReindexResult> {
  const { data, error } = await platformApi.POST('/api/v1/environments/{envId}/knowledge-bases/{kbId}/reindex', {
    params: { path: { envId, kbId } }
  });
  if (error) throw error;
  return data as unknown as ReindexResult;
}

export interface SaveKnowledgeBaseInput {
  embeddingModelConfigId: string | null;
  chunkingConfig: Record<string, unknown>;
  /** the sourceCommitSha the form was loaded against — the stale-base check */
  baseCommitSha: string | null;
  /**
   * The whole stored `retrieval` object (replaces it); omit to leave retrieval unchanged. Build it
   * with `lib/retrieval-settings.ts`'s `buildRetrievalPayload` so unrelated keys survive.
   */
  retrieval?: Record<string, unknown>;
}

export async function saveKnowledgeBase(
  envId: string,
  kbId: string,
  input: SaveKnowledgeBaseInput
): Promise<KnowledgeBaseChangeResult> {
  const put = platformApi.PUT as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- see header comment
  const { data, error } = await put('/api/v1/environments/{envId}/knowledge-bases/{kbId}/changes', {
    params: { path: { envId, kbId } },
    body: input
  });
  if (error) throw error;
  return data as unknown as KnowledgeBaseChangeResult;
}

/** Same runtime narrowing as `tools/api/service.ts`'s `isStaleBaseError` — the 409 body shape is identical across every git-backed change-proposal endpoint. */
export function isStaleBaseError(error: unknown): error is StaleBaseError {
  return (
    typeof error === 'object' &&
    error !== null &&
    'errorCode' in error &&
    (error as { errorCode?: unknown }).errorCode === 'STALE_BASE'
  );
}

/*
 * Source writes go through the knowledge base's git change path (kb.yaml first). A direct commit or
 * gitless write answers 201/200/204 with the served row; on a protected environment the edit is a
 * pull request: 202 with no body (`undefined` here) and the row unchanged until it merges — the KB's
 * `pendingPrUrl` shows the PR. A kb.yaml that changed underneath is 409 STALE_BASE.
 */
export interface KbSourceInput {
  /** `UPLOADED_OBJECT` is upload-only (`uploadKbSource`); the JSON API rejects it. */
  sourceType: Exclude<KbSourceType, 'UPLOADED_OBJECT'>;
  uri: string;
}

export async function createKbSource(kbId: string, input: KbSourceInput): Promise<KbSourceView | undefined> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await post('/api/v1/knowledge-bases/{kbId}/sources', {
    params: { path: { kbId } },
    body: input
  });
  if (error) throw error;
  return data as KbSourceView | undefined;
}

export async function updateKbSource(
  kbId: string,
  sourceId: string,
  input: KbSourceInput
): Promise<KbSourceView | undefined> {
  const put = platformApi.PUT as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await put('/api/v1/knowledge-bases/{kbId}/sources/{sourceId}', {
    params: { path: { kbId, sourceId } },
    body: input
  });
  if (error) throw error;
  return data as KbSourceView | undefined;
}

export async function deleteKbSource(kbId: string, sourceId: string): Promise<void> {
  const del = platformApi.DELETE as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { error } = await del('/api/v1/knowledge-bases/{kbId}/sources/{sourceId}', {
    params: { path: { kbId, sourceId } }
  });
  if (error) throw error;
}

/**
 * `POST /api/v1/knowledge-bases/{kbId}/sources/batch` — batch URL-source add
 * (a per-URL success/failure report, not one opaque result). Matches
 * `KnowledgeBaseSourceController.BatchUrlSourceRequest`/`BatchUrlSourceResponse`
 * (`{urls}` in, `{total, succeeded, failed, results: [{uri, success, source, error}]}` out). Not in the generated OpenAPI snapshot yet — `as any` cast
 * per this file's header comment, same treatment as every other hand-authored write here.
 */
export async function batchCreateKbSources(kbId: string, urls: string[]): Promise<KbSourceBatchResult> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await post('/api/v1/knowledge-bases/{kbId}/sources/batch', {
    params: { path: { kbId } },
    body: { urls }
  });
  if (error) throw error;
  return data as unknown as KbSourceBatchResult;
}

/**
 * `POST /api/v1/knowledge-bases/{kbId}/test-query` — retrieval-quality test query. Confirmed
 * against `KnowledgeBaseTestQueryController.TestQueryRequest`/
 * `KnowledgeBaseTestQueryService.TestQueryResult` (`{query, maxResults}` in — `maxResults` nullable
 * on the Java side, so omitted rather than sent as `undefined` when not given here —
 * `{query, maxResults, matches: [{text, score, sourceId, sourceUri}]}` out; no chat/generation
 * call, purely the retrieval step) once the concurrent backend pass landed it. Same `as any` cast
 * treatment as `batchCreateKbSources` above (not in the generated OpenAPI snapshot yet).
 */
export async function testQueryKnowledgeBase(kbId: string, query: string, maxResults?: number): Promise<KbTestQueryResult> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await post('/api/v1/knowledge-bases/{kbId}/test-query', {
    params: { path: { kbId } },
    body: maxResults ? { query, maxResults } : { query }
  });
  if (error) throw error;
  return data as unknown as KbTestQueryResult;
}

/**
 * `POST /api/v1/environments/{envId}/knowledge-bases/test-query` — the primary "test as chat"
 * surface: this tests retrieval across every published (`syncStatus ===
 * 'CLEAN'`) KB in the environment that has an embedding model configured, not a single KB.
 * Confirmed against `KnowledgeBaseTestQueryController.testQueryEnvironment`/
 * `KnowledgeBaseTestQueryService.queryEnvironment` — see `types/platform.ts`'s
 * `EnvKbTestQueryResult` header comment for the full grouped-by-KB-plus-conditional-combined-
 * ranking response shape. The single-KB `testQueryKnowledgeBase` above still exists on the backend
 * but is no longer this feature's primary entry point.
 */
export async function testQueryEnvironmentKnowledgeBases(envId: string, query: string, maxResults?: number): Promise<EnvKbTestQueryResult> {
  const post = platformApi.POST as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await post('/api/v1/environments/{envId}/knowledge-bases/test-query', {
    params: { path: { envId } },
    body: maxResults ? { query, maxResults } : { query }
  });
  if (error) throw error;
  return data as unknown as EnvKbTestQueryResult;
}

function readCsrfCookie(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
  return match ? decodeURIComponent(match[1]) : null;
}

/**
 * `POST /api/v1/knowledge-bases/{kbId}/sources/upload` — the real file-upload endpoint
 * (multipart, PDF/txt/md, real PDF text extraction via Apache PDFBox on the backend).
 * Built against a best-informed guess of the concurrent backend pass's contract ahead of it
 * landing: a single `multipart/form-data` field named `file`, one call per file uploaded (the
 * "Add content" modal's Import pane loops this over every selected file so multiple files still
 * upload "in one go" from the user's point of view, each with its own progress/success/failure —
 * confirm/adjust to a real multi-file request shape once `KnowledgeBaseController`/
 * `KnowledgeBaseSourceController` actually exposes this route) — returns the newly-created source,
 * same `KbSourceView` shape `createKbSource`/`batchCreateKbSources` already return.
 *
 * Written directly against `XMLHttpRequest` rather than `platformApi`/`fetch` — `openapi-fetch`
 * has no per-request upload-progress hook, and `fetch`'s `ReadableStream` request-body upload
 * progress isn't reliably supported across browsers yet; `xhr.upload.onprogress` is the
 * well-supported way to drive antd `Upload`'s own progress bar via its `customRequest`'s
 * `onProgress` callback. Same CSRF-header-echo convention as `client.ts`/`typed-client.ts`
 * (`X-XSRF-TOKEN` echoing the `XSRF-TOKEN` cookie), deliberately NOT setting `Content-Type` itself
 * — the browser needs to set that header (including the multipart boundary) from the `FormData`
 * body itself.
 */
export function uploadKbSource(
  kbId: string,
  file: File,
  onProgress?: (percent: number) => void
): Promise<KbSourceView | undefined> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('POST', `/api/v1/knowledge-bases/${kbId}/sources/upload`);
    xhr.withCredentials = true;
    const csrf = readCsrfCookie();
    if (csrf) xhr.setRequestHeader('X-XSRF-TOKEN', csrf);

    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable && onProgress) {
        onProgress(Math.round((event.loaded / event.total) * 100));
      }
    };

    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          resolve(xhr.responseText ? (JSON.parse(xhr.responseText) as KbSourceView) : undefined);
        } catch {
          reject(new Error('Upload succeeded but the server response could not be parsed.'));
        }
        return;
      }
      let message = `Upload failed (${xhr.status})`;
      try {
        const body = JSON.parse(xhr.responseText) as { message?: string };
        if (body?.message) message = body.message;
      } catch {
        // non-JSON error body — keep the generic status-based message
      }
      reject(new Error(message));
    };

    xhr.onerror = () => reject(new Error('Network error during upload.'));

    const formData = new FormData();
    formData.append('file', file);
    xhr.send(formData);
  });
}
