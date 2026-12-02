import type { NextConfig } from 'next';

// The Java backend's origin as reachable from *this Next.js server process* (compose:
// `http://backend:8080`; host dev: the published `http://localhost:28080`). See
// src/lib/platform-api/config.ts's INTERNAL_ORIGIN. Deliberately never falls back to
// NEXT_PUBLIC_PLATFORM_ORIGIN: this app (23000) and the backend (28080) are always different
// origins, so that fallback would point every rewrite back at this server. Behind one shared
// origin in a real deployment, set PLATFORM_INTERNAL_ORIGIN explicitly.
const internalOrigin = process.env.PLATFORM_INTERNAL_ORIGIN ?? 'http://localhost:28080';

const nextConfig: NextConfig = {
  // Lets a second `next dev` run beside the shared one (Next 16 locks `.next/dev`), e.g.
  // `NEXT_DIST_DIR=.next-23020 bun run dev -- -p 23020`. Unset → the default `.next`.
  ...(process.env.NEXT_DIST_DIR ? { distDir: process.env.NEXT_DIST_DIR } : {}),
  output: process.env.BUILD_STANDALONE === 'true' ? 'standalone' : undefined,
  transpilePackages: ['geist'],
  experimental: {
    // How long the `rewrites()` proxy below waits for the backend before answering a plain-text
    // 500 "Internal Server Error" itself (Next's default: 30 s, `proxy-request.js`). Some real
    // requests legitimately run longer than that: connection draft tests call live models
    // (the backend bounds the language-model one at ~25 s — `ModelConnectionDraftTester`), vector
    // database round trips touch every environment, KB ingests and merges do real work. 120 s
    // keeps those answering with their real result or error; anything slower is a hung backend.
    proxyTimeout: 120_000
  },
  compiler: {
    removeConsole: process.env.NODE_ENV === 'production'
  },
  // Client-side fetches/EventSource calls use same-origin relative paths; these rewrites proxy
  // them (cookies included) to the backend at `internalOrigin`, so the backend needs no CORS
  // config for this app's origin (23000 vs. 28080 are different origins).
  //
  // This app is also the single browser-facing origin for the session/SSO login flow: `/auth`
  // (the backend's auth API, see infra/CLAUDE.md "Auth API"), `/oauth2` and `/login/oauth2` (the
  // per-org SSO round trip — never a bare `/login`, which is this app's own page), `/logout`,
  // `/bff`, plus springdoc's `/v3/api-docs` and `/swagger-ui`. Next's proxy replaces the Host
  // header but sends X-Forwarded-Host/-Port/-Proto, and the backend runs with
  // `server.forward-headers-strategy: framework`, so Spring's `{baseUrl}` redirects resolve to
  // this app's origin. Re-check that if Next.js ever changes how rewrites proxy.
  async rewrites() {
    return [
      { source: '/api/v1/:path*', destination: `${internalOrigin}/api/v1/:path*` },
      { source: '/bff/:path*', destination: `${internalOrigin}/bff/:path*` },
      { source: '/auth/:path*', destination: `${internalOrigin}/auth/:path*` },
      { source: '/oauth2/:path*', destination: `${internalOrigin}/oauth2/:path*` },
      { source: '/login/oauth2/:path*', destination: `${internalOrigin}/login/oauth2/:path*` },
      { source: '/logout', destination: `${internalOrigin}/logout` },
      // Voiceflow V4 runtime (sessions/interact/SSE) and its public attachment URLs
      // (/v4/files/<token>/<name>, built from platform.public-base-url = this origin).
      { source: '/v4/:path*', destination: `${internalOrigin}/v4/:path*` },
      // Custom human handoff: the customer's handoff service POSTs agent events to
      // /handoff/webhook/custom (HandoffWebhookController; Bearer / HMAC auth, no session or CSRF).
      { source: '/handoff/:path*', destination: `${internalOrigin}/handoff/:path*` },
      // Swagger UI (`/swagger-ui/index.html`) first loads `/v3/api-docs/swagger-config`, then the
      // spec at `/v3/api-docs` (and any group under `/v3/api-docs/<group>`) — a bare `/v3/api-docs`
      // rewrite alone 404'd the config ("Failed to load remote configuration").
      // `/swagger-ui.html` is springdoc's redirect entry point to `/swagger-ui/index.html`.
      { source: '/v3/api-docs', destination: `${internalOrigin}/v3/api-docs` },
      { source: '/v3/api-docs/:path*', destination: `${internalOrigin}/v3/api-docs/:path*` },
      { source: '/swagger-ui.html', destination: `${internalOrigin}/swagger-ui.html` },
      { source: '/swagger-ui/:path*', destination: `${internalOrigin}/swagger-ui/:path*` }
    ];
  }
};

export default nextConfig;
