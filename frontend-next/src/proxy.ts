import { NextResponse } from 'next/server';
import type { NextRequest } from 'next/server';
import { POST_LOGIN_NEXT_COOKIE, REQUEST_PATH_HEADER, safeNextPath } from '@/lib/platform-api/next-path';

/**
 * Two jobs, both for "a signed-out deep link keeps its destination":
 *
 * 1. Stamp the requested path+query on the request (`x-platform-path`) so `(platform)/layout.tsx`
 *    can redirect a signed-out visitor to `/login?next=<that path>` — Server Component layouts
 *    have no pathname of their own.
 * 2. Org SSO always comes back to `/` (the backend's success URL). `login-form.tsx` leaves the
 *    destination in a short-lived `post_login_next` cookie before leaving for the IdP; the first
 *    request to `/` afterwards consumes it here (same-origin paths only, via `safeNextPath`) and
 *    redirects there. If the visitor isn't actually signed in, the target page's own session gate
 *    sends them back to `/login?next=…`, so nothing is lost.
 */
export function proxy(req: NextRequest) {
  const { pathname, search } = req.nextUrl;

  if (pathname === '/') {
    const pending = req.cookies.get(POST_LOGIN_NEXT_COOKIE)?.value;
    if (pending !== undefined) {
      const next = safeNextPath(decodeURIComponentSafe(pending));
      const res = next && next !== '/' ? NextResponse.redirect(new URL(next, req.url)) : NextResponse.next();
      res.cookies.delete(POST_LOGIN_NEXT_COOKIE);
      return res;
    }
  }

  const headers = new Headers(req.headers);
  headers.set(REQUEST_PATH_HEADER, `${pathname}${search}`);
  return NextResponse.next({ request: { headers } });
}

function decodeURIComponentSafe(v: string): string {
  try {
    return decodeURIComponent(v);
  } catch {
    return '';
  }
}

export const config = {
  matcher: [
    '/((?!_next|[^?]*\\.(?:html?|css|js(?!on)|jpe?g|webp|png|gif|svg|ttf|woff2?|ico|csv|docx?|xlsx?|zip|webmanifest)).*)',
    '/(api|trpc)(.*)'
  ]
};
