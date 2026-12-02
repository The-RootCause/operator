/**
 * The Java backend's BROWSER-facing origin — used for anything the browser itself resolves:
 * client-component fetches, and any `redirect()` target (a Next.js `redirect()` in a Server
 * Component becomes an HTTP 3xx the *browser* follows, so it must be a URL the browser can
 * resolve, never a Docker-internal hostname). This app IS that origin (see `next.config.ts`'s
 * `rewrites()` — the backend's own OAuth2/session endpoints are proxied through this app's own
 * origin so the whole login flow stays same-origin), published at `localhost:23000`.
 */
const ORIGIN = process.env.NEXT_PUBLIC_PLATFORM_ORIGIN ?? 'http://localhost:23000';

/**
 * The Java backend's origin for SERVER-SIDE fetches only (Server Components, route handlers) —
 * genuinely different from `ORIGIN` once this app runs *inside* Docker Compose: `backend` (the
 * Compose service DNS name) only resolves from inside another container on the same network.
 * `infra/docker-compose.yml` sets this to `http://backend:8080`; a host-run `bun run dev` defaults
 * to the published `http://localhost:28080`. NOT prefixed `NEXT_PUBLIC_` on purpose: it must stay a
 * runtime-only, server-only variable.
 *
 * Deliberately does NOT fall back to `ORIGIN` — matches `next.config.ts`'s `internalOrigin`. This
 * app (23000) and the backend (28080) are always different origins; falling back would loop
 * every server-side call back through this app's own rewrite proxy.
 */
export const INTERNAL_ORIGIN = process.env.PLATFORM_INTERNAL_ORIGIN ?? 'http://localhost:28080';

/**
 * REST API base for client components — deliberately a RELATIVE path, not `${ORIGIN}/api/v1`.
 * This app is published on its own host port (`localhost:23000`, see infra/docker-compose.yml),
 * which is a different browser *origin* than the backend (`localhost:28080`) even though both are
 * `localhost` — cookies are domain-scoped, not port-scoped, but the browser's fetch/XHR/EventSource
 * same-origin policy IS port-scoped. Without this, an absolute-URL fetch from client code is
 * blocked by CORS (no Access-Control-Allow-Origin header — the backend has no CORS config for
 * this app's origin, and shouldn't need one). A relative path keeps the browser's request
 * same-origin; `next.config.ts`'s `rewrites()` proxies it server-side to the real backend instead.
 */
export const API_BASE_URL = '/api/v1';

/** REST API base for server components/route handlers — see `INTERNAL_ORIGIN`. */
export const INTERNAL_API_BASE_URL = `${INTERNAL_ORIGIN}/api/v1`;

/** BFF-specific endpoints outside `/api/v1`, browser-resolved — OAuth2 login/logout redirects. */
export const BFF_ORIGIN = ORIGIN;

/** BFF-specific endpoints outside `/api/v1`, for server-side fetches — see `INTERNAL_ORIGIN`. */
export const INTERNAL_BFF_ORIGIN = INTERNAL_ORIGIN;
