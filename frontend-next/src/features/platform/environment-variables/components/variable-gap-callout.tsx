'use client';

import Link from 'next/link';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { useCreateEnvironmentVariable } from '../api/mutations';
import { announceChange } from '../lib/announce-change';
import type { Gap } from '../lib/matrix';

/**
 * The design's red "X isn't set on Y, so Z will fail there" strip. "Copy from main" really copies
 * (a `POST` of this environment's value and declaration into the other one) — only possible for a
 * plain value; a secret's value is never returned, so for those it links to that environment's
 * Variables page.
 */
export function GapCallout({
  gap,
  more,
  fromEnvName,
  orgId,
  projectId
}: {
  gap: Gap;
  more: number;
  fromEnvName: string;
  orgId: string;
  projectId: string;
}) {
  const targetId = gap.env?.id ?? '';
  const createInTarget = useCreateEnvironmentVariable(targetId);
  const current = gap.row.current;
  const consumers = [...new Set(gap.row.refs.map((r) => r.name))];
  const envName = gap.env?.name ?? 'another environment';

  return (
    <div className='bg-danger-soft text-danger-text flex items-center gap-2.5 rounded-tile px-4 py-3 text-body'>
      <Icons.alertCircle size={19} className='shrink-0' />
      <div className='min-w-0 flex-1'>
        {gap.row.key} isn't set on {envName}
        {consumers.length > 0 ? <>, so {consumers.join(' and ')} will fail there.</> : '.'}
        {more > 0 && (
          <>
            {' '}
            {more} more gap{more === 1 ? '' : 's'} across environments.
          </>
        )}
      </div>
      {current && !current.isSecret ? (
        <button
          type='button'
          disabled={createInTarget.isPending || !targetId}
          className='text-danger-text shrink-0 font-medium underline disabled:opacity-60'
          onClick={() =>
            createInTarget.mutate(
              {
                key: current.key,
                value: current.value ?? '',
                isSecret: false,
                ...(current.type ? { type: current.type } : {}),
                ...(current.description ? { description: current.description } : {})
              },
              {
                onSuccess: (result) =>
                  announceChange(result, `Copied ${current.key} to ${envName}`),
                onError: () => toast.error(`Couldn't copy ${current.key}. Try again.`)
              }
            )
          }
        >
          Copy from {fromEnvName}
        </button>
      ) : (
        targetId && (
          <Link
            href={`/orgs/${orgId}/projects/${projectId}/env/${targetId}/variables`}
            className='text-danger-text hover:text-danger-text shrink-0 font-medium underline'
          >
            Set on {envName}
          </Link>
        )
      )}
    </div>
  );
}
