'use client';

import { SectionCard } from '@/components/platform/ds';
import { Toggle } from '@/components/platform/connection-wizard/primitives';
import { RoleGate } from '@/components/platform/role-gate';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import type { Environment } from '@/types/platform';
import { toast } from 'sonner';
import { useSetEnvironmentProtected } from '../api/mutations';
import { protectionDescription } from '../lib/protection';

/**
 * "Protected" setting on the environment overview (`PATCH /api/v1/environments/{envId}`
 * `{isProtected}`, ADMIN — gated with `RoleGate`). Git-backed project: edits become pull/merge
 * requests. Gitless project (no pull requests): direct edits are refused and the environment only
 * changes by merging another environment into it (docs/gitless.md "Protected environments").
 */
export function EnvironmentProtectionCard({
  orgId,
  projectId,
  environment,
  isGitless
}: {
  orgId: string;
  projectId: string;
  environment: Environment;
  isGitless: boolean;
}) {
  const setProtected = useSetEnvironmentProtected(projectId, environment.id);

  function change(next: boolean) {
    setProtected.mutate(next, {
      onSuccess: () => toast.success(next ? `${environment.name} is now protected.` : `${environment.name} is now open.`),
      onError: (err) =>
        toast.error(mutationErrorMessage(err, getErrorMessage(err, "Couldn't change the environment's protection.")))
    });
  }

  return (
    <SectionCard title='Protection' description='Control how changes reach this environment.'>
      <div className='flex flex-wrap items-center justify-between gap-3'>
        <div className='flex min-w-0 flex-col gap-0.5'>
          <div className='text-ink text-body font-medium'>Protected</div>
          <div className='text-ink-4 text-meta'>{protectionDescription(isGitless)}</div>
        </div>
        <RoleGate orgId={orgId}>
          <Toggle
            label='Protected'
            checked={environment.isProtected}
            disabled={setProtected.isPending}
            onChange={change}
          />
        </RoleGate>
      </div>
    </SectionCard>
  );
}
