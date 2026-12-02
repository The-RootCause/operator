'use client';

/**
 * Shared empty/blocked states for API failures — the one place a page turns a classified API error
 * (`classifyApiError` in `@/lib/platform-api/errors`) into UI:
 *
 * - `NotFoundState` — 404: an unknown id, or one in an org the caller isn't a member of (the backend
 *   deliberately answers both with 404). Always offers a way back.
 * - `ForbiddenState` — 403: signed in, but the org role is too low (`@orgAccess.atLeast(...)`).
 *   Never a fake "off"/"empty" state, never "try again".
 * - `ErrorState` — anything else, with a retry.
 * - `ApiErrorState` — picks one of the three from the error.
 * - `QueryBoundary` — `Suspense` + an error boundary wired to React Query's reset, so a
 *   `useSuspenseQuery` failure renders the right state in place instead of a skeleton forever or
 *   the global "Something went wrong" screen. `(platform)/error.tsx` is the route-level fallback
 *   for anything a page doesn't wrap itself.
 *
 * Visuals follow `ds.tsx` (tokens only, `IconTile`, semantic radii).
 */

import { Icons } from '@/components/icons';
import { IconTile } from '@/components/platform/ds';
import { classifyApiError, getErrorMessage } from '@/lib/platform-api/errors';
import { cn } from '@/lib/utils';
import { QueryErrorResetBoundary } from '@tanstack/react-query';
import { Button, Skeleton } from 'antd';
import Link from 'next/link';
import * as React from 'react';

type StateAction = { href: string; label: string } | { onClick: () => void; label: string };

function StateShell({
  icon,
  tone,
  title,
  children,
  actions,
  compact,
  className
}: {
  icon: React.ReactNode;
  tone: 'neutral' | 'warning' | 'danger';
  title: string;
  children?: React.ReactNode;
  actions?: StateAction[];
  /** Inline (inside a card/section) instead of a full-page block. */
  compact?: boolean;
  className?: string;
}) {
  return (
    <div
      role={tone === 'danger' ? 'alert' : 'status'}
      className={cn(
        'flex flex-col items-center text-center',
        compact ? 'gap-2.5 px-6 py-8' : 'gap-3.5 px-6 py-16',
        className
      )}
    >
      <IconTile tone={tone} size={compact ? 36 : 44}>
        {icon}
      </IconTile>
      <div className='flex max-w-md flex-col gap-1.5'>
        <h2 className={cn('text-ink font-semibold', compact ? 'text-sm' : 'text-title')}>{title}</h2>
        {children && <div className='text-ink-3 text-body leading-normal'>{children}</div>}
      </div>
      {actions && actions.length > 0 && (
        <div className='mt-1 flex flex-wrap items-center justify-center gap-2'>
          {actions.map((a, i) =>
            'href' in a ? (
              <Link key={a.label} href={a.href}>
                <Button type={i === 0 ? 'primary' : 'default'}>{a.label}</Button>
              </Link>
            ) : (
              <Button key={a.label} type={i === 0 ? 'primary' : 'default'} onClick={a.onClick}>
                {a.label}
              </Button>
            )
          )}
        </div>
      )}
    </div>
  );
}

export function NotFoundState({
  title = 'Something’s missing',
  description = 'This doesn’t exist, was deleted, or belongs to an organization you’re not a member of.',
  actions,
  compact,
  className
}: {
  title?: string;
  description?: React.ReactNode;
  actions?: StateAction[];
  compact?: boolean;
  className?: string;
}) {
  return (
    <StateShell
      icon={<Icons.search size={compact ? 18 : 22} />}
      tone='neutral'
      title={title}
      actions={actions}
      compact={compact}
      className={className}
    >
      {description}
    </StateShell>
  );
}

export function ForbiddenState({
  title = 'You need admin access',
  description,
  requiredRole = 'ADMIN',
  what,
  actions,
  compact,
  className
}: {
  title?: string;
  description?: React.ReactNode;
  /** The lowest org role that can see this (backend matrix: infra/CLAUDE.md "Org authorization"). */
  requiredRole?: 'ADMIN' | 'OWNER';
  /** What is hidden, e.g. "API keys" — used in the default description. */
  what?: string;
  actions?: StateAction[];
  compact?: boolean;
  className?: string;
}) {
  const who = requiredRole === 'OWNER' ? 'an organization owner' : 'an organization admin or owner';
  return (
    <StateShell
      icon={<Icons.lockPerson size={compact ? 18 : 22} />}
      tone='warning'
      title={requiredRole === 'OWNER' && title === 'You need admin access' ? 'You need owner access' : title}
      actions={actions}
      compact={compact}
      className={className}
    >
      {description ?? `${what ? `${what} are` : 'This is'} only available to ${who}. Ask one of them if you need a change here.`}
    </StateShell>
  );
}

export function ErrorState({
  title = 'Couldn’t load this',
  error,
  onRetry,
  actions = [],
  compact,
  className
}: {
  title?: string;
  error?: unknown;
  onRetry?: () => void;
  actions?: StateAction[];
  compact?: boolean;
  className?: string;
}) {
  return (
    <StateShell
      icon={<Icons.error size={compact ? 18 : 22} />}
      tone='danger'
      title={title}
      actions={onRetry ? [{ label: 'Try again', onClick: onRetry }, ...actions] : actions}
      compact={compact}
      className={className}
    >
      {getErrorMessage(error, 'Something went wrong. Try again in a moment.')}
    </StateShell>
  );
}

/** Picks the state for `error`: 404 → not found, 403 → forbidden, everything else → error + retry. */
export function ApiErrorState({
  error,
  onRetry,
  notFoundActions,
  forbiddenRole,
  forbiddenWhat,
  compact,
  className
}: {
  error: unknown;
  onRetry?: () => void;
  notFoundActions?: StateAction[];
  forbiddenRole?: 'ADMIN' | 'OWNER';
  forbiddenWhat?: string;
  compact?: boolean;
  className?: string;
}) {
  const kind = classifyApiError(error);
  if (kind === 'not-found') return <NotFoundState actions={notFoundActions} compact={compact} className={className} />;
  if (kind === 'forbidden')
    return <ForbiddenState requiredRole={forbiddenRole} what={forbiddenWhat} compact={compact} className={className} />;
  if (kind === 'unauthorized')
    return (
      <ErrorState
        title='You’re signed out'
        error={{ message: 'Your session ended. Sign in again to continue.' }}
        actions={[{ href: '/login', label: 'Sign in' }]}
        compact={compact}
        className={className}
      />
    );
  return <ErrorState error={error} onRetry={onRetry} compact={compact} className={className} />;
}

/* ------------------------------------------------------------------------------------------------
 * Error boundary (no extra dependency — React's class API is all this needs).
 * --------------------------------------------------------------------------------------------- */

type BoundaryProps = {
  children: React.ReactNode;
  renderFallback: (args: { error: unknown; reset: () => void }) => React.ReactNode;
  onReset?: () => void;
  /** Changing any of these clears a caught error (e.g. the route params). */
  resetKeys?: unknown[];
};

class ErrorBoundary extends React.Component<BoundaryProps, { error: unknown; caught: boolean }> {
  state = { error: null as unknown, caught: false };

  static getDerivedStateFromError(error: unknown) {
    return { error, caught: true };
  }

  componentDidUpdate(prev: BoundaryProps) {
    if (!this.state.caught) return;
    const a = prev.resetKeys ?? [];
    const b = this.props.resetKeys ?? [];
    if (a.length !== b.length || a.some((v, i) => !Object.is(v, b[i]))) this.reset();
  }

  reset = () => {
    this.props.onReset?.();
    this.setState({ error: null, caught: false });
  };

  render() {
    if (this.state.caught) return this.props.renderFallback({ error: this.state.error, reset: this.reset });
    return this.props.children;
  }
}

/**
 * `Suspense` + error boundary for a `useSuspenseQuery` subtree. Renders the classified state in
 * place of `children` (a 403 inside one settings section doesn't blank the whole page).
 */
export function QueryBoundary({
  children,
  fallback = <Skeleton active paragraph={{ rows: 4 }} />,
  notFoundActions,
  forbiddenRole,
  forbiddenWhat,
  compact = true,
  resetKeys,
  renderError
}: {
  children: React.ReactNode;
  fallback?: React.ReactNode;
  notFoundActions?: StateAction[];
  forbiddenRole?: 'ADMIN' | 'OWNER';
  forbiddenWhat?: string;
  compact?: boolean;
  resetKeys?: unknown[];
  /** Full override of the error UI. */
  renderError?: (args: { error: unknown; reset: () => void }) => React.ReactNode;
}) {
  return (
    <QueryErrorResetBoundary>
      {({ reset: resetQueries }) => (
        <ErrorBoundary
          onReset={resetQueries}
          resetKeys={resetKeys}
          renderFallback={({ error, reset }) =>
            renderError ? (
              renderError({ error, reset })
            ) : (
              <ApiErrorState
                error={error}
                onRetry={reset}
                notFoundActions={notFoundActions}
                forbiddenRole={forbiddenRole}
                forbiddenWhat={forbiddenWhat}
                compact={compact}
              />
            )
          }
        >
          <React.Suspense fallback={fallback}>{children}</React.Suspense>
        </ErrorBoundary>
      )}
    </QueryErrorResetBoundary>
  );
}
