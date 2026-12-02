'use client';

import { ApiErrorState } from '@/components/platform/states';
import { parentHref } from '@/components/platform/state-links';
import { useQueryErrorResetBoundary } from '@tanstack/react-query';
import { usePathname } from 'next/navigation';
import * as React from 'react';

/**
 * Route-level error boundary for every page under the platform shell (it renders inside
 * `PlatformShell`, so the sidebar/topbar stay usable). Classifies the error the same way
 * `QueryBoundary` does: an unknown/foreign id (404) gets a not-found state with a way back, a
 * too-low role (403) a "you need admin access" state, anything else the generic retry. Before
 * this existed, an unknown id fell through to the global "Something went wrong" screen.
 */
export default function PlatformError({ error, reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const pathname = usePathname();
  const { reset: resetQueries } = useQueryErrorResetBoundary();

  React.useEffect(() => {
    // Expected API outcomes (404/403) aren't bugs — only log the rest.
    const status = (error as { httpStatus?: unknown }).httpStatus;
    if (typeof status !== 'number') console.error(error);
  }, [error]);

  const up = parentHref(pathname);
  return (
    <ApiErrorState
      error={error}
      onRetry={() => {
        resetQueries();
        reset();
      }}
      notFoundActions={[up, { href: '/', label: 'Go to home' }].filter(
        (a, i, all) => all.findIndex((b) => b.href === a.href) === i
      )}
    />
  );
}
