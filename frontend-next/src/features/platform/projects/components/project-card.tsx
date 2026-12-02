'use client';

import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { useState } from 'react';
import { useEnvRunErrors } from '@/features/platform/conversations/lib/run-errors';
import { conversationsQueryOptions } from '@/features/platform/conversations/api/queries';
import { Icons } from '@/components/icons';
import { IconTile } from '@/components/platform/ds';
import { useOrgRole } from '@/hooks/use-org-role';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { plural } from '../lib/relative-time';
import type { Project } from '@/types/platform';
import { VcsMark } from '@/components/icons/type-icons';

/**
 * Project card in the design's card language (org overview): brand icon tile, name, versioning
 * line (repo or "Built-in versioning"), a meta row of real counts (environments, agents in the
 * default environment), arrow affordance. The whole card is the link. Shared by the org overview and
 * the projects list. "N today" counts today's conversations in the default environment; "Model key rejected" shows
 * when the default environment's latest conversation errored on a provider auth rejection
 * (`useEnvRunErrors`).
 */
export function ProjectCard({ orgId, project }: { orgId: string; project: Project }) {
  const { data: environments } = useQuery(environmentsQueryOptions(project.id));
  const defaultEnv = environments?.find((e) => e.isDefault) ?? environments?.[0];
  const { data: agents } = useQuery({ ...agentsQueryOptions(defaultEnv?.id ?? ''), enabled: !!defaultEnv });
  // "N today": real count of today's conversations in the default environment.
  const [todayFrom] = useState(() => {
    const d = new Date();
    d.setHours(0, 0, 0, 0);
    return d.toISOString();
  });
  const { data: today } = useQuery({
    ...conversationsQueryOptions(defaultEnv?.id ?? '', { from: todayFrom }),
    enabled: !!defaultEnv
  });
  const runErrors = useEnvRunErrors(defaultEnv?.id);
  const hasRepo = !!project.githubRepoOwner && !!project.githubRepoName;

  return (
    <Link
      href={`/orgs/${orgId}/projects/${project.id}`}
      className='group border-border bg-card hover:border-border-strong flex flex-col gap-4 rounded-card border p-5 transition-colors'
    >
      <div className='flex items-center gap-3'>
        <IconTile tone='brand' size={40} className='rounded-tile'>
          <Icons.chatbot className='size-[22px]' />
        </IconTile>
        <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
          <div className='text-ink truncate text-base font-semibold'>{project.name}</div>
          <div className='text-ink-4 flex items-center gap-1 text-xs'>
            {hasRepo ? (
              <>
                <Icons.github className='size-3.5 shrink-0' />
                <span className='truncate'>
                  {project.githubRepoOwner}/{project.githubRepoName}
                </span>
              </>
            ) : (
              <>
                <Icons.database className='size-3.5 shrink-0' />
                Built-in versioning
              </>
            )}
          </div>
        </div>
        <Icons.arrowRight className='text-ink-4 group-hover:text-ink size-5 transition-colors' />
      </div>
      <div className='text-ink-2 flex flex-wrap items-center gap-x-4 gap-y-1 text-meta'>
        <span className='flex items-center gap-[5px]'>
          <VcsMark project={project} size={16} className='text-ink-4' />
          {environments ? plural(environments.length, 'environment') : '…'}
        </span>
        <span className='flex items-center gap-[5px]'>
          <Icons.agents className='text-ink-4 size-4' />
          {agents ? plural(agents.length, 'agent') : '…'}
        </span>
        {today && (
          <span className='flex items-center gap-[5px]'>
            <Icons.messages className='text-ink-4 size-4' />
            {today.length} today
          </span>
        )}
      </div>
      {runErrors.latestIsAuth && (
        <div className='bg-danger-soft text-danger-text flex items-center gap-2 rounded-button px-2.5 py-2 text-meta'>
          <Icons.alertCircle className='size-4 shrink-0' />
          Model key rejected · replies failing
        </div>
      )}
    </Link>
  );
}

/**
 * Dashed "New project" tile that opens the create-project modal. Creating a project is ADMIN+
 * (same rule as the header's "New project" button behind `RoleGate`), so for a member the tile is
 * disabled and says why instead of opening a form that then 403s.
 */
export function NewProjectCard({ orgId, onClick }: { orgId: string; onClick: () => void }) {
  const reason = useOrgRole(orgId).reason('ADMIN');
  return (
    <button
      type='button'
      onClick={onClick}
      disabled={!!reason}
      aria-disabled={!!reason}
      title={reason}
      className='border-border-strong text-ink-3 enabled:hover:border-primary flex min-h-[150px] flex-col items-center justify-center gap-2.5 rounded-card border-[length:var(--border-width-thick)] border-dashed p-5 text-center transition-colors disabled:cursor-not-allowed disabled:opacity-60'
    >
      <span className='bg-primary-soft text-primary inline-flex size-10 items-center justify-center rounded-tile'>
        <Icons.add className='size-[22px]' />
      </span>
      <span className='text-ink text-sm font-semibold'>New project</span>
      <span className='max-w-[240px] text-meta leading-normal'>
        {reason ?? 'Start a blank project with a main environment.'}
      </span>
    </button>
  );
}
