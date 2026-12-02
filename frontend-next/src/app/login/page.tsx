import { safeNextPath } from '@/lib/platform-api/next-path';
import { getServerSession } from '@/lib/platform-api/session';
import type { Metadata } from 'next';
import { redirect } from 'next/navigation';
import { LoginForm } from './login-form';

export const metadata: Metadata = {
  title: 'Sign in'
};

/**
 * Custom sign-in page ("Sign in"). Lives OUTSIDE the `(platform)` route group so
 * it isn't session-gated, and renders no app shell. The identity provider is a hidden engine: the
 * form posts to the backend's `/auth/login` (see `lib/platform-api/auth-client.ts`), no IdP
 * branding or redirects in the normal password path. Already signed in → straight to `?next=` (same-
 * origin paths only) or `/`.
 */
export default async function LoginPage({
  searchParams
}: {
  searchParams: Promise<{ next?: string | string[]; error?: string | string[] }>;
}) {
  const { next, error } = await searchParams;
  const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
  const session = await getServerSession();
  if (session) redirect(safeNextPath(first(next)) ?? '/');
  return <LoginForm next={first(next)} error={first(error)} />;
}
