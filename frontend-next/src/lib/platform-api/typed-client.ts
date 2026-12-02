'use client';

// A typed `openapi-fetch` client bound to the real backend's generated OpenAPI paths
// (`../../types/generated/platform-api.d.ts`, from `../../../openapi/platform.json` — see
// `bun run api:codegen`). This is the "leverage codegen" counterpart to `client.ts`'s
// `apiFetch<T>()`: every call site gets the request path, path/query params, and response body
// typed straight from the real backend contract, instead of a hand-typed generic. It wraps the
// exact same CSRF-header-echo / 401-event behavior as `client.ts` via an `openapi-fetch`
// middleware, so both can coexist — `apiFetch` for anything not (yet) covered by the checked-in
// spec snapshot (e.g. `/bff/session`), this client for everything under `/api/v1/**`.

import createClient, { type Middleware } from 'openapi-fetch';
import type { paths } from '@/types/generated/platform-api';
import { UNAUTHORIZED_EVENT } from './client';
import { INTERNAL_ORIGIN } from './config';

function readCsrfCookie(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
  return match ? decodeURIComponent(match[1]) : null;
}

/**
 * Forwards the incoming request's cookies when running server-side — a server-side `fetch` has no
 * browser cookie jar, so `credentials: 'include'` (below) is a no-op there; this is the SSR
 * equivalent of `server.ts`'s `serverApiFetch` doing the same via `cookies()` from `next/headers`.
 * Imported dynamically (not statically) so this file stays safe to bundle for the browser too —
 * `next/headers` can't run there, and `typeof window` guards keep it from ever trying to.
 */
const serverCookieMiddleware: Middleware = {
  async onRequest({ request }) {
    if (typeof window !== 'undefined') return request;
    const { cookies } = await import('next/headers');
    const cookieStore = await cookies();
    const cookieHeader = cookieStore.toString();
    if (cookieHeader) request.headers.set('Cookie', cookieHeader);
    return request;
  }
};

const csrfAndAuthMiddleware: Middleware = {
  onRequest({ request }) {
    if (typeof window === 'undefined') return request;
    if (request.method !== 'GET') {
      const csrf = readCsrfCookie();
      if (csrf) request.headers.set('X-XSRF-TOKEN', csrf);
    }
    return request;
  },
  onResponse({ response }) {
    if (typeof window !== 'undefined' && response.status === 401) {
      window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
    }
    return response;
  }
};

/**
 * Every non-2xx response leaves here with a JSON object body that carries the HTTP status as
 * `httpStatus` (see `errors.ts`'s `getHttpStatus`). Two real problems this closes for every call
 * site at once:
 *
 * - Several backend 404s are `ResponseEntity.notFound().build()` — **no body at all**.
 *   `openapi-fetch` then returns `{ error: undefined, data: undefined }`, so the usual
 *   `if (error) throw error; return data` silently returned `undefined` and React Query threw
 *   "Query data cannot be undefined" (the agent-detail page crashed this way). Now `error` is always truthy.
 * - The thrown value is the parsed body, which never knew its status, so pages couldn't tell a
 *   404 (not found) from a 403 (needs a higher role) from a 500. `httpStatus` fixes that
 *   without changing what callers already read (`errorCode`, `message`, `status` of a merge 409…).
 *
 * The response status itself is unchanged, so call sites that branch on `response.status` still
 * work. Plain-text bodies (e.g. a proxy's "Internal Server Error") are kept as `message`.
 */
const errorStatusMiddleware: Middleware = {
  async onResponse({ response }) {
    if (response.ok) return response;
    const text = await response.clone().text().catch(() => '');
    let parsed: unknown;
    try {
      parsed = text ? JSON.parse(text) : undefined;
    } catch {
      parsed = undefined;
    }
    const base: Record<string, unknown> =
      parsed && typeof parsed === 'object' && !Array.isArray(parsed)
        ? (parsed as Record<string, unknown>)
        : text && text.length < 500
          ? { message: text }
          : {};
    const body = { errorCode: defaultErrorCode(response.status), ...base, httpStatus: response.status };
    const headers = new Headers(response.headers);
    headers.delete('content-length');
    headers.delete('content-encoding');
    headers.set('content-type', 'application/json');
    return new Response(JSON.stringify(body), { status: response.status, statusText: response.statusText, headers });
  }
};

function defaultErrorCode(status: number): string {
  if (status === 401) return 'UNAUTHORIZED';
  if (status === 403) return 'FORBIDDEN';
  if (status === 404) return 'NOT_FOUND';
  if (status === 409) return 'CONFLICT';
  return status >= 500 ? 'SERVER_ERROR' : 'BAD_REQUEST';
}

// A relative `baseUrl` (a same-origin browser request, proxied by `next.config.ts`'s
// `rewrites()`) only resolves in an actual browser — `openapi-fetch` constructs a real `Request`
// object internally from `baseUrl + path` before any middleware ever runs, and Node's
// `fetch`/undici throws `Failed to parse URL from /api/v1/...` on a relative URL with no base.
// This module's code still *executes on the server* during SSR of any client component that
// calls `platformApi` from inside a Suspense boundary — "use client" only means "also ship this
// to the browser", not "the server never runs it" — so `baseUrl` must be genuinely absolute
// (`INTERNAL_ORIGIN`, same one `server.ts`'s `serverApiFetch` uses) whenever this module is
// evaluated server-side. `typeof window` is checked once here, at module-init time, not per
// request — safe because the server bundle and the browser bundle are separate module instances
// (Node has no `window` at all, ever; the browser always does), unlike a per-request check inside
// a middleware, which would run too late to affect how `openapi-fetch` already built the request.
const baseUrl = typeof window === 'undefined' ? INTERNAL_ORIGIN : '';

export const platformApi = createClient<paths>({
  baseUrl,
  credentials: 'include'
});

platformApi.use(serverCookieMiddleware);
platformApi.use(csrfAndAuthMiddleware);
platformApi.use(errorStatusMiddleware);
