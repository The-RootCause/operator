/**
 * Post-sign-in return destination (`/login?next=…`) — shared by the server (`(platform)/layout.tsx`
 * building the redirect, `login/page.tsx`, `proxy.ts`) and the client (`login-form.tsx`). No
 * `'use client'`/`next/headers` here so both sides can import it.
 */

/** Cookie that carries `next` across the org-SSO round trip (the IdP callback always lands on `/`). */
export const POST_LOGIN_NEXT_COOKIE = 'post_login_next';

/** Request header `proxy.ts` sets so Server Components know the path being rendered. */
export const REQUEST_PATH_HEADER = 'x-platform-path';

const PROBE_ORIGIN = 'http://same-origin.invalid';

/**
 * Only same-origin relative paths are honoured: must start with a single `/`, must resolve to this
 * origin (rejects `//host`, `/\host`, `/%5Chost`-style tricks and anything with a scheme), and never
 * points back into the sign-in flow (`/login`, `/auth/*`, `/logout`, `/oauth2/*`). Returns the
 * normalised path+search+hash, or `null`.
 */
export function safeNextPath(next: string | null | undefined): string | null {
  if (!next || typeof next !== 'string' || next.length > 2048) return null;
  if (!next.startsWith('/') || next.startsWith('//') || next.includes('\\')) return null;
  // eslint-disable-next-line no-control-regex -- rejecting control characters is the point
  if (/[\u0000-\u001f\u007f]/.test(next)) return null;
  let url: URL;
  try {
    url = new URL(next, PROBE_ORIGIN);
  } catch {
    return null;
  }
  if (url.origin !== PROBE_ORIGIN) return null;
  const path = url.pathname;
  if (
    path === '/login' ||
    path.startsWith('/login/') ||
    path.startsWith('/auth/') ||
    path === '/logout' ||
    path.startsWith('/oauth2/')
  ) {
    return null;
  }
  return `${url.pathname}${url.search}${url.hash}`;
}

/** `/login`, carrying `next` when it is a safe destination other than the root. */
export function loginPathWithNext(next: string | null | undefined, extra?: Record<string, string>): string {
  const safe = safeNextPath(next);
  const params = new URLSearchParams();
  if (safe && safe !== '/') params.set('next', safe);
  for (const [k, v] of Object.entries(extra ?? {})) params.set(k, v);
  const qs = params.toString();
  return qs ? `/login?${qs}` : '/login';
}
