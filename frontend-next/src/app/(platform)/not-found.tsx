'use client';

import { NotFoundState } from '@/components/platform/states';
import { parentHref } from '@/components/platform/state-links';
import { usePathname } from 'next/navigation';

/**
 * In-shell not-found state for every `notFound()` under the platform routes (the org / project /
 * environment layouts and detail pages call it via `ensureFound` when the id is unknown).
 * Offers the nearest existing parent page plus home.
 */
export default function PlatformNotFound() {
  const up = parentHref(usePathname());
  const actions = up.href === '/' ? [up] : [up, { href: '/', label: 'Go to home' }];
  return <NotFoundState actions={actions} />;
}
