'use client';

import { API_BASE_URL } from './config';
import { ApiError } from './errors';

/** Fired on any 401 so a top-level listener can redirect to the login flow. */
export const UNAUTHORIZED_EVENT = 'platform-api:unauthorized';

/** Exported so the sign-in page / sign-out helper (`auth-client.ts`) reuse the same CSRF read. */
export function readCsrfCookie(): string | null {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
  return match ? decodeURIComponent(match[1]) : null;
}

export interface ApiFetchOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
}

/**
 * Client-component fetch wrapper against the Java backend's `/api/v1/**`: CSRF-header
 * echo, a 401 event, and a uniform error shape.
 */
export async function apiFetch<T>(path: string, options: ApiFetchOptions = {}): Promise<T> {
  const method = options.method ?? 'GET';

  const headers: Record<string, string> = { Accept: 'application/json' };
  if (options.body !== undefined) headers['Content-Type'] = 'application/json';
  if (method !== 'GET') {
    const csrf = readCsrfCookie();
    if (csrf) headers['X-XSRF-TOKEN'] = csrf;
  }

  const response = await fetch(`${API_BASE_URL}${path}`, {
    method,
    headers,
    credentials: 'include',
    body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
    signal: options.signal
  });

  if (response.status === 401) {
    window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT));
    throw new ApiError(401, undefined, 'Unauthorized');
  }

  const contentType = response.headers.get('content-type') ?? '';
  const parsed = contentType.includes('application/json') ? await response.json().catch(() => undefined) : undefined;

  if (!response.ok) {
    throw new ApiError(response.status, parsed);
  }

  return parsed as T;
}
