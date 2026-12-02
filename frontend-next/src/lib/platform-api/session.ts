import { cookies, headers } from "next/headers";
import { INTERNAL_BFF_ORIGIN } from "./config";
import { loginPathWithNext, REQUEST_PATH_HEADER } from "./next-path";

/** `GET /bff/session` 200 body. `user.id` is the platform user id; orgs/roles are live from the DB. */
export interface PlatformSession {
  user?: { id?: string; name?: string; email?: string };
  /** Org slugs the user is a member of. */
  orgs?: string[];
  /** `ROLE_ORG_<orgSlug>_<OWNER|ADMIN|MEMBER>` per membership. */
  roles?: string[];
}

/**
 * Server-side session check — call from a Server Component (layout/page), never a route handler
 * that itself needs to stay edge/cacheable. Forwards the incoming request's cookies so the Java
 * backend sees the same httpOnly session cookie the browser has.
 * `GET /bff/session` returns `200` with
 * `{user?: {email?: string}}` when authenticated, anything else means "not signed in" — never throw
 * on that, just report `null`. Uses `INTERNAL_BFF_ORIGIN`, not `BFF_ORIGIN` — this fetch happens
 * server-side, so it needs whatever origin is actually reachable from *this process* (a Docker
 * container, or a host-run dev process), not the browser-facing one.
 */
export async function getServerSession(): Promise<PlatformSession | null> {
  const cookieStore = await cookies();
  const cookieHeader = cookieStore.toString();

  try {
    const res = await fetch(`${INTERNAL_BFF_ORIGIN}/bff/session`, {
      headers: cookieHeader ? { Cookie: cookieHeader } : undefined,
      cache: "no-store",
    });
    if (res.status !== 200) return null;
    return (await res.json()) as PlatformSession;
  } catch {
    return null;
  }
}

/**
 * Where an unauthenticated user is sent: this app's OWN `/login` page (a Next.js route, NOT proxied
 * to the backend). It signs in headlessly via the backend's `POST /auth/login` (or starts org SSO
 * via `GET /auth/sso-discovery` → `/auth/sso/<orgSlug>`, which redirects to the org's own IdP). The
 * backend owns users/sessions itself (plain Spring Security). Contract: infra/CLAUDE.md "Auth API".
 */
export function loginUrl(next?: string | null): string {
  return loginPathWithNext(next);
}

/**
 * The path (+ query) of the page being rendered, as `proxy.ts` stamps it on the request
 * (`x-platform-path`) — Server Component layouts get no pathname of their own. Used to send a
 * signed-out deep link to `/login?next=<that page>`.
 */
export async function currentRequestPath(): Promise<string | null> {
  return (await headers()).get(REQUEST_PATH_HEADER);
}
