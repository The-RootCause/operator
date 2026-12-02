"use client";

/**
 * Client-side calls for the custom sign-in UI (`src/app/login`) — the Java backend's `/auth/*`
 * endpoints (plain Spring Security: users/passwords/sessions live in the platform DB; proxied by
 * `next.config.ts`). Contract (infra/CLAUDE.md "Auth API"):
 *
 * - `GET /auth/csrf` → 204, sets the `XSRF-TOKEN` cookie (called before every POST if missing)
 * - `POST /auth/login {username, password}` (`username` may be an email) → 200 `{ok:true, redirect}` |
 *   401 `{error:'invalid_credentials', message}` (also while locked out after repeated failures) |
 *   400 `{error:'invalid_request'}` | 409 `{error:'mfa_required'}` (reserved, never sent today).
 *   `idp_unavailable` is only produced client-side when the backend is unreachable.
 * - `GET /auth/sso-discovery?email=` → `{sso:true, loginUrl:'/auth/sso/<orgSlug>'}` | `{sso:false}`
 * - `POST /auth/logout` → 200 `{redirect:'/login'}`
 *
 * Every mutating call echoes the `XSRF-TOKEN` cookie via `readCsrfCookie` (same helper `apiFetch`
 * uses). Deliberately NOT `apiFetch` itself: it throws away the response body on 401 and fires the
 * global unauthorized event, both wrong for a login form.
 */

import { readCsrfCookie } from "./client";

export type LoginResult =
  | { ok: true; redirect: string }
  | {
      ok: false;
      error:
        | "invalid_credentials"
        | "invalid_request"
        | "idp_unavailable"
        | "unsupported_stage"
        | "unknown";
      message?: string;
    };

/** `GET /auth/csrf` (204) makes the backend issue the `XSRF-TOKEN` cookie if we don't have one yet. */
async function ensureCsrfCookie(): Promise<string | null> {
  let token = readCsrfCookie();
  if (token) return token;
  await fetch("/auth/csrf", { credentials: "include" }).catch(() => undefined);
  token = readCsrfCookie();
  return token;
}

async function readJson(
  res: Response,
): Promise<Record<string, unknown> | undefined> {
  const type = res.headers.get("content-type") ?? "";
  if (!type.includes("application/json")) return undefined;
  return (await res.json().catch(() => undefined)) as
    Record<string, unknown> | undefined;
}

export async function login(
  username: string,
  password: string,
): Promise<LoginResult> {
  const csrf = await ensureCsrfCookie();
  let res: Response;
  try {
    res = await fetch("/auth/login", {
      method: "POST",
      credentials: "include",
      headers: {
        Accept: "application/json",
        "Content-Type": "application/json",
        ...(csrf ? { "X-XSRF-TOKEN": csrf } : {}),
      },
      body: JSON.stringify({ username, password }),
    });
  } catch {
    return { ok: false, error: "idp_unavailable" };
  }
  const body = await readJson(res);
  if (res.ok && body?.ok) {
    return {
      ok: true,
      redirect: typeof body.redirect === "string" ? body.redirect : "/",
    };
  }
  const error = body?.error;
  const message = typeof body?.message === "string" ? body.message : undefined;
  // 409: a sign-in step this UI doesn't implement (reserved for MFA) — one generic message.
  if (
    error === "mfa_required" ||
    error === "unsupported_stage" ||
    res.status === 409
  ) {
    return { ok: false, error: "unsupported_stage", message };
  }
  if (error === "invalid_credentials" || res.status === 401)
    return { ok: false, error: "invalid_credentials", message };
  if (error === "invalid_request" || res.status === 400)
    return { ok: false, error: "invalid_request", message };
  if (
    error === "idp_unavailable" ||
    res.status === 502 ||
    res.status === 503 ||
    res.status === 404
  ) {
    return { ok: false, error: "idp_unavailable", message };
  }
  return { ok: false, error: "unknown", message };
}

export type SsoDiscovery =
  { sso: true; loginUrl: string } | { sso: false } | { error: true };

export async function discoverSso(email: string): Promise<SsoDiscovery> {
  try {
    const res = await fetch(
      `/auth/sso-discovery?email=${encodeURIComponent(email)}`,
      {
        credentials: "include",
        headers: { Accept: "application/json" },
      },
    );
    const body = await readJson(res);
    if (res.ok && body?.sso === true && typeof body.loginUrl === "string")
      return { sso: true, loginUrl: body.loginUrl };
    if (res.ok && body?.sso === false) return { sso: false };
    return { error: true };
  } catch {
    return { error: true };
  }
}

/** `POST /auth/logout`, then a full-page navigation to the returned redirect (fallback `/login`). */
export async function signOut(): Promise<void> {
  let target = "/login";
  try {
    const csrf = await ensureCsrfCookie();
    const res = await fetch("/auth/logout", {
      method: "POST",
      credentials: "include",
      headers: {
        Accept: "application/json",
        ...(csrf ? { "X-XSRF-TOKEN": csrf } : {}),
      },
    });
    const body = await readJson(res);
    if (res.ok && typeof body?.redirect === "string") target = body.redirect;
  } catch {
    // fall through to /login
  }
  window.location.assign(target);
}

/** Re-exported for existing client call sites — the implementation is shared with the server. */
export { safeNextPath } from "./next-path";
