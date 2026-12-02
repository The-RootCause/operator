import { cookies } from 'next/headers';
import { INTERNAL_API_BASE_URL } from './config';
import { ApiError } from './errors';

function readCsrfCookie(cookieStore: Awaited<ReturnType<typeof cookies>>): string | null {
  return cookieStore.get('XSRF-TOKEN')?.value ?? null;
}

/**
 * Server-component fetch wrapper against the Java backend's `/api/v1/**`, forwarding the
 * incoming request's cookies (httpOnly session cookie BFF auth — this process never holds a
 * token). Use inside `queryClient.prefetchQuery`/`fetchQuery` calls in server components
 * (client components use `apiFetch`). GET-only in practice
 * (server components don't mutate) but the shape is generic. Uses `INTERNAL_API_BASE_URL`, not the
 * browser-facing `API_BASE_URL` — see config.ts's `INTERNAL_ORIGIN` for why they can genuinely
 * differ (this runs server-side, possibly inside a Docker container where the browser-facing
 * hostname isn't reachable).
 */
export async function serverApiFetch<T>(path: string): Promise<T> {
  const cookieStore = await cookies();
  const cookieHeader = cookieStore.toString();

  const response = await fetch(`${INTERNAL_API_BASE_URL}${path}`, {
    headers: { Accept: 'application/json', ...(cookieHeader ? { Cookie: cookieHeader } : {}) },
    cache: 'no-store'
  });

  const contentType = response.headers.get('content-type') ?? '';
  const parsed = contentType.includes('application/json') ? await response.json().catch(() => undefined) : undefined;

  if (!response.ok) {
    throw new ApiError(response.status, parsed);
  }

  return parsed as T;
}

/**
 * Server-component POST wrapper — same cookie-forwarding as {@link serverApiFetch}, plus the
 * `X-XSRF-TOKEN` header echo `client.ts`'s `apiFetch` does for every mutating browser request (see
 * `../../../CLAUDE.md`'s "CSRF" section). Reads the cookie via `cookies()` rather than
 * `document.cookie` (no DOM here), otherwise identical: the incoming request's own `XSRF-TOKEN`
 * cookie (set on an earlier page load / session-establishing request) is echoed back verbatim.
 * Added for `POST /api/v1/orgs/auto-join` (`src/app/page.tsx`), the first genuinely mutating call a
 * Server Component in this app needs to make.
 */
export async function serverApiPost<T>(path: string): Promise<T> {
  const cookieStore = await cookies();
  const cookieHeader = cookieStore.toString();
  const csrf = readCsrfCookie(cookieStore);

  const response = await fetch(`${INTERNAL_API_BASE_URL}${path}`, {
    method: 'POST',
    headers: {
      Accept: 'application/json',
      ...(cookieHeader ? { Cookie: cookieHeader } : {}),
      ...(csrf ? { 'X-XSRF-TOKEN': csrf } : {})
    },
    cache: 'no-store'
  });

  const contentType = response.headers.get('content-type') ?? '';
  const parsed = contentType.includes('application/json') ? await response.json().catch(() => undefined) : undefined;

  if (!response.ok) {
    throw new ApiError(response.status, parsed);
  }

  return parsed as T;
}
