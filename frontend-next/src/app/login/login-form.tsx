'use client';

import { Icons } from '@/components/icons';
import { discoverSso, login } from '@/lib/platform-api/auth-client';
import { POST_LOGIN_NEXT_COOKIE, safeNextPath } from '@/lib/platform-api/next-path';
import { cn } from '@/lib/utils';
import * as React from 'react';

type Notice = { tone: 'danger' | 'neutral'; text: string } | null;

const FIELD =
  'border-input bg-card text-ink placeholder:text-ink-5 focus-visible:border-primary focus-visible:ring-focus-ring h-11 w-full rounded-input border px-3 text-sm outline-none transition-colors focus-visible:ring-3 disabled:opacity-60 aria-invalid:border-danger';

/** Left-panel illustration from the design: `main` with a `feature/refunds` branch merging back. */
function BranchArt() {
  const mono = { font: 'var(--font-size-xs) var(--font-family-mono)' };
  return (
    <svg viewBox='0 0 520 120' width={520} height={120} className='max-w-full' aria-hidden>
      <text x='0' y='12' fill='var(--ink-4)' style={mono}>
        main
      </text>
      <rect x='0' y='29' width='520' height='2' fill='var(--inverse-line)' />
      <rect x='150' y='30' width='2' height='60' fill='var(--inverse-line)' />
      <rect x='150' y='89' width='250' height='2' fill='var(--brand-bright)' />
      <line x1='401' y1='30' x2='401' y2='90' stroke='var(--brand-bright)' strokeWidth='2' strokeDasharray='4 3' />
      <circle cx='36' cy='30' r='6' fill='var(--inverse-foreground)' />
      <circle cx='151' cy='30' r='6' fill='var(--inverse-foreground)' />
      <circle cx='276' cy='90' r='6' fill='var(--brand-bright)' />
      <circle cx='401' cy='30' r='6' fill='var(--inverse)' stroke='var(--brand-bright)' strokeWidth='2' />
      <text x='170' y='112' fill='var(--brand-bright)' style={mono}>
        feature/refunds
      </text>
    </svg>
  );
}

/** Friendly copy for `/login?error=<code>` (e.g. bounced back from a failed SSO callback). */
const ERROR_COPY: Record<string, string> = {
  sso_not_configured: 'Single sign-on isn’t set up for your organization yet — sign in with your password.',
  sso_failed: 'Single sign-on didn’t complete. Try again, or sign in with your password.',
  access_denied: 'Sign-in was cancelled or denied by your identity provider.',
  session_expired: 'Your session expired. Sign in again to continue.'
};

export function errorCopy(code: string | undefined): string | null {
  if (!code) return null;
  return ERROR_COPY[code] ?? 'Something went wrong signing you in. Try again.';
}

export function LoginForm({ next, error }: { next?: string; error?: string }) {
  const [username, setUsername] = React.useState('');
  const [password, setPassword] = React.useState('');
  const [showPassword, setShowPassword] = React.useState(false);
  const [pending, setPending] = React.useState<'password' | 'sso' | null>(null);
  const initialError = errorCopy(error);
  const [notice, setNotice] = React.useState<Notice>(initialError ? { tone: 'danger', text: initialError } : null);
  const [invalid, setInvalid] = React.useState(false);
  const usernameRef = React.useRef<HTMLInputElement>(null);
  // Focus the first field on mount (the sign-in page has a single purpose).
  React.useEffect(() => usernameRef.current?.focus(), []);

  async function onSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (pending) return;
    if (!username.trim() || !password) {
      setInvalid(true);
      setNotice({ tone: 'danger', text: 'Enter your email or username and your password.' });
      return;
    }
    setPending('password');
    setNotice(null);
    setInvalid(false);
    const result = await login(username.trim(), password);
    if (result.ok) {
      window.location.assign(safeNextPath(next) ?? result.redirect ?? '/');
      return;
    }
    setPending(null);
    if (result.error === 'invalid_credentials') {
      setInvalid(true);
      setNotice({ tone: 'danger', text: result.message || 'That email/username and password don’t match.' });
    } else if (result.error === 'unsupported_stage') {
      setNotice({ tone: 'neutral', text: 'This account needs a sign-in step that isn’t supported yet.' });
    } else if (result.error === 'invalid_request') {
      setInvalid(true);
      setNotice({ tone: 'danger', text: 'Enter your email or username and your password.' });
    } else if (result.error === 'idp_unavailable') {
      setNotice({ tone: 'danger', text: 'Sign-in is temporarily unavailable. Try again in a moment.' });
    } else {
      setNotice({ tone: 'danger', text: result.message || 'Something went wrong signing you in. Try again.' });
    }
  }

  async function onSso() {
    if (pending) return;
    const email = username.trim();
    if (!email.includes('@')) {
      setNotice({ tone: 'neutral', text: 'Enter your work email below, then choose Continue with SSO.' });
      usernameRef.current?.focus();
      return;
    }
    setPending('sso');
    setNotice(null);
    const result = await discoverSso(email);
    if ('sso' in result && result.sso) {
      // The IdP round trip always lands back on `/`; `proxy.ts` picks the destination up from
      // this short-lived cookie there. Same-origin paths only.
      const dest = safeNextPath(next);
      if (dest && dest !== '/') {
        document.cookie = `${POST_LOGIN_NEXT_COOKIE}=${encodeURIComponent(dest)}; path=/; max-age=600; samesite=lax`;
      }
      window.location.assign(result.loginUrl);
      return;
    }
    setPending(null);
    setNotice(
      'sso' in result
        ? { tone: 'neutral', text: 'No SSO is configured for that domain — sign in with your password.' }
        : { tone: 'danger', text: 'Sign-in is temporarily unavailable. Try again in a moment.' }
    );
  }

  return (
    <div className='bg-background text-foreground flex min-h-dvh'>
      {/* Left: brand panel (inverse surface) — 816 of 1440px in the design. */}
      <aside className='bg-inverse text-inverse-foreground hidden shrink-0 basis-[56.67%] flex-col justify-between px-16 py-14 lg:flex'>
        <div className='flex items-center gap-2.5'>
          <span className='bg-inverse-foreground text-inverse flex size-7 items-center justify-center rounded-button text-mark leading-none font-semibold tracking-tight italic'>
            a
          </span>
          <span className='text-title font-semibold'>Agent Platform</span>
        </div>
        <div className='flex flex-col gap-7'>
          <h1 className='text-hero leading-display font-semibold tracking-tight'>
            Agents, versioned
            <br />
            <em className='text-brand-bright font-semibold'>like code.</em>
          </h1>
          <p className='text-inverse-muted max-w-[460px] text-base leading-relaxed text-pretty'>
            Each environment is a branch and each edit is a commit. Fork, review and merge your agents
            the same way your team ships software.
          </p>
          <div className='mt-3'>
            <BranchArt />
          </div>
        </div>
        <div className='text-ink-3 font-mono text-xs'>Self-hosted · open source</div>
      </aside>

      {/* Right: the form — 380px column, 22px rhythm. */}
      <main className='flex flex-1 items-center justify-center px-6 py-12'>
        <div className='flex w-full max-w-[380px] flex-col gap-[22px]'>
          <div className='flex items-center gap-2.5 lg:hidden'>
            <span className='bg-inverse text-inverse-foreground flex size-7 items-center justify-center rounded-button text-mark leading-none font-semibold italic'>
              a
            </span>
            <span className='text-title font-semibold'>Agent Platform</span>
          </div>
          <div className='flex flex-col gap-1.5'>
            <h2 className='text-h1 font-semibold tracking-snug'>Sign in</h2>
            <p className='text-ink-3 text-sm'>Continue to your workspace.</p>
          </div>

          <button
            type='button'
            onClick={onSso}
            disabled={pending !== null}
            className='border-input bg-card text-ink hover:bg-surface-subtle focus-visible:ring-focus-ring flex h-11 w-full items-center justify-center gap-2 rounded-input border text-sm font-medium transition-colors outline-none focus-visible:ring-3 disabled:opacity-60'
          >
            {pending === 'sso' ? <Icons.spinner size={18} className='animate-spin' /> : <Icons.apiKeys size={18} />}
            Continue with SSO
          </button>

          <div className='text-ink-5 flex items-center gap-3 text-xs'>
            <span className='bg-border h-px flex-1' />
            or with email
            <span className='bg-border h-px flex-1' />
          </div>

          <form onSubmit={onSubmit} noValidate className='flex flex-col gap-[22px]'>
            <div className='flex flex-col gap-1.5'>
              <label htmlFor='login-username' className='text-ink text-body font-medium'>
                Email or username
              </label>
              <input
                ref={usernameRef}
                id='login-username'
                name='username'
                type='text'
                autoComplete='username'
                autoCapitalize='none'
                spellCheck={false}
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                aria-invalid={invalid || undefined}
                aria-describedby={notice ? 'login-notice' : undefined}
                disabled={pending !== null}
                className={FIELD}
              />
            </div>
            <div className='flex flex-col gap-1.5'>
              <div className='flex items-center justify-between text-body'>
                <label htmlFor='login-password' className='text-ink font-medium'>
                  Password
                </label>
                {/* Shown because the design has it; there is no reset flow yet, so it's inert
                    (aria-disabled) with a "coming soon" tooltip. */}
                <span
                  role='link'
                  aria-disabled='true'
                  className='text-primary cursor-not-allowed'
                  title='Password reset is coming soon — ask your administrator'
                >
                  Forgot password?
                </span>
              </div>
              <div className='relative'>
                <input
                  id='login-password'
                  name='password'
                  type={showPassword ? 'text' : 'password'}
                  autoComplete='current-password'
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  aria-invalid={invalid || undefined}
                  aria-describedby={notice ? 'login-notice' : undefined}
                  disabled={pending !== null}
                  className={cn(FIELD, 'pr-11', !showPassword && password && 'tracking-secret')}
                />
                <button
                  type='button'
                  onClick={() => setShowPassword((v) => !v)}
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                  aria-pressed={showPassword}
                  className='text-ink-4 hover:text-ink focus-visible:ring-focus-ring absolute top-1/2 right-2 flex size-8 -translate-y-1/2 items-center justify-center rounded-nav outline-none focus-visible:ring-3'
                >
                  {showPassword ? <Icons.eyeOff size={18} /> : <Icons.eye size={18} />}
                </button>
              </div>
            </div>

            {notice && (
              <div
                id='login-notice'
                role={notice.tone === 'danger' ? 'alert' : 'status'}
                className={cn(
                  'flex items-start gap-2 rounded-tile border px-3 py-2.5 text-body leading-5',
                  notice.tone === 'danger'
                    ? 'bg-danger-soft text-danger-text border-danger-border'
                    : 'bg-surface-subtle text-ink-3 border-border'
                )}
              >
                {notice.tone === 'danger' ? (
                  <Icons.alertCircle size={16} className='mt-0.5 shrink-0' />
                ) : (
                  <Icons.info size={16} className='mt-0.5 shrink-0' />
                )}
                {notice.text}
              </div>
            )}

            <button
              type='submit'
              disabled={pending !== null}
              aria-busy={pending === 'password'}
              className='bg-primary hover:bg-primary-hover text-primary-foreground focus-visible:ring-focus-ring flex h-11 w-full items-center justify-center gap-2 rounded-input text-sm font-medium transition-colors outline-none focus-visible:ring-3 disabled:opacity-70'
            >
              {pending === 'password' && <Icons.spinner size={16} className='animate-spin' />}
              {pending === 'password' ? 'Signing in…' : 'Sign in'}
            </button>
          </form>

          <p className='text-ink-5 text-xs leading-normal'>
            Your organization&apos;s identity provider handles sign-in. Trouble signing in? Ask your
            administrator.
          </p>
        </div>
      </main>
    </div>
  );
}
