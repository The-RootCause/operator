'use client';

import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { Icons } from '@/components/icons';
import { BrandIcon } from '@/components/icons/brands';
import { Button } from 'antd';
import { IconTile, SectionCard } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { CreateEnvironmentDrawerTrigger } from '@/features/platform/environments/components/create-environment-drawer';
import {
  environmentsQueryOptions,
  environmentSyncSummaryQueryOptions
} from '@/features/platform/environments/api/queries';
import { canMergeDirectly, envRole, trafficShare, type EnvRole } from '@/features/platform/environments/lib/pipeline';
import { mergePreviewQueryOptions } from '@/features/platform/merge/api/queries';
import { trafficSplitsQueryOptions } from '@/features/platform/traffic-splits/api/queries';
import { projectQueryOptions } from '../api/queries';
import { projectRepoUrl } from '../lib/repo-url';
import { plural } from '../lib/relative-time';
import { EnvPipelineCard, type PipelineCardData } from './env-pipeline-card';
import { ProjectActivityCard } from './project-activity-card';
import { OverviewCard } from './overview-card';
import { ReregisterWebhookButton } from './reregister-webhook-button';
import type { Environment } from '@/types/platform';

/**
 * Project overview: project header (icon tile, versioning mode / repo link,
 * "New environment"), the environments as a wrapping card grid — the default environment first on the
 * inverse surface, then canaries, feature and other envs by name (see `EnvPipelineCard` for what
 * backs each line) — then "Changes waiting to merge" + "Activity". Deliberately NOT a linear
 * "promote →" chain: environments have no promotion order, and merges only work between an env and
 * the one it was forked from, so arrows between arbitrary neighbours were false. Each card instead
 * states its own relationship to the default env (ahead/behind, or "not forked from it"). The grid
 * wraps (min card width), so 10+ environments stay readable at 1280px.
 *
 * Replaces the old environments DataTable + filter sidebar + KPI row. Forking lives on the
 * environment overview (19 opens from there) and "New environment" here; the old per-row "Merge"
 * modal is replaced by links into the full merge page (`.../merge?target=`), which now is the
 * reviewable change request. There is no project-level settings page (the backend has none), so
 * the header links to the org settings and says so ("Organization settings") instead of the old
 * "Project settings" label that silently opened org settings.
 *
 * "Open change requests" has no backend list (no numbered PRs/merge requests are exposed), so
 * the rows are the closest honest thing: every non-default environment with
 * changes ahead of the default one, from `GET /environments/{id}/merge-preview`.
 */
export function ProjectOverviewView({ orgId, projectId }: { orgId: string; projectId: string }) {
  const { data: project } = useSuspenseQuery(projectQueryOptions(projectId));
  const { data: environments } = useSuspenseQuery(environmentsQueryOptions(projectId));

  const isGitless = !project.githubRepoOwner || !project.githubRepoName;
  const defaultEnv = environments.find((e) => e.isDefault);
  const others = environments.filter((e) => e.id !== defaultEnv?.id);
  const envBase = (envId: string) => `/orgs/${orgId}/projects/${projectId}/env/${envId}`;

  const { data: defaultSplits } = useQuery({ ...trafficSplitsQueryOptions(defaultEnv?.id ?? ''), enabled: !!defaultEnv });
  const summaries = useQueries({ queries: environments.map((e) => environmentSyncSummaryQueryOptions(e.id)) });
  // Only pairs that can merge are previewed (fork lineage) — the rest used to 400 on every load.
  const mergeable = others.map((e) => canMergeDirectly(e, defaultEnv, isGitless));
  const aheadQs = useQueries({
    queries: others.map((e, i) => ({
      ...mergePreviewQueryOptions(e.id, defaultEnv?.id ?? ''),
      retry: false,
      enabled: !!defaultEnv && mergeable[i]
    }))
  });
  // The reverse preview only runs once the forward one succeeded.
  const behindQs = useQueries({
    queries: others.map((e, i) => ({
      ...mergePreviewQueryOptions(defaultEnv?.id ?? '', e.id),
      retry: false,
      enabled: !!defaultEnv && isGitless && mergeable[i] && !!aheadQs[i]?.isSuccess
    }))
  });

  const cards: PipelineCardData[] = overviewOrder(
    environments.map((env, i) => {
      const share = trafficShare(env, defaultEnv?.id, defaultSplits);
      const oi = others.findIndex((o) => o.id === env.id);
      return {
        env,
        role: envRole(env, share),
        share,
        summary: summaries[i]?.data,
        ahead: oi >= 0 ? aheadQs[oi]?.data : undefined,
        behind: oi >= 0 ? behindQs[oi]?.data : undefined,
        previewLoading: oi >= 0 ? mergeable[oi] && !!aheadQs[oi]?.isLoading : false,
        previewUnavailable: oi >= 0 ? !mergeable[oi] || !!aheadQs[oi]?.isError : false
      };
    })
  );

  const pending = others
    .map((env, i) => ({ env, preview: aheadQs[i]?.data }))
    .filter((p) => p.preview && p.preview.aheadBy + p.preview.changedFiles.length > 0);

  const repoUrl = projectRepoUrl(project);

  return (
    <div className='flex flex-1 flex-col gap-[22px]'>
      <div className='flex flex-wrap items-end justify-between gap-4'>
        <div className='flex min-w-0 items-center gap-3.5'>
          <IconTile tone='brand' size={48} className='rounded-card'>
            <Icons.chatbot className='size-[26px]' />
          </IconTile>
          <div className='flex min-w-0 flex-col gap-1.5'>
            <h2 className='text-ink truncate text-display-sm leading-none font-semibold tracking-tight'>{project.name}</h2>
            {isGitless ? (
              <div className='text-ink-3 flex items-center gap-1.5 text-body'>
                <Icons.database className='size-[15px]' />
                Built-in versioning ·
                <Link href={`/orgs/${orgId}/settings?tab=github-app`} className='text-primary hover:text-primary-hover'>
                  Connect GitHub
                </Link>
              </div>
            ) : (
              <a
                href={repoUrl ?? undefined}
                target='_blank'
                rel='noreferrer'
                className='text-ink-3 flex items-center gap-1.5 text-body hover:underline'
              >
                <BrandIcon provider={project.gitProvider ?? 'GITHUB'} size={15} variant='bare' decorative />
                {project.githubRepoOwner}/{project.githubRepoName}
              </a>
            )}
          </div>
        </div>
        <div className='flex flex-wrap items-center gap-2'>
          <ReregisterWebhookButton orgId={orgId} project={project} />
          <Link href={`/orgs/${orgId}/projects/${projectId}/integrations`}>
            <Button className='gap-1.5 px-3' icon={<Icons.supportAgent size={17} />}>Integrations</Button>
          </Link>
          <Link href={`/orgs/${orgId}/settings`}>
            <Button className='gap-1.5 px-3' icon={<Icons.settings size={17} />}>Organization settings</Button>
          </Link>
          <CreateEnvironmentDrawerTrigger projectId={projectId} />
        </div>
      </div>

      {environments.length === 0 ? (
        <SectionCard>
          <div className='text-ink-4 py-6 text-center text-body'>No environments yet — create one to get started.</div>
        </SectionCard>
      ) : (
        <div className='grid grid-cols-[repeat(auto-fill,minmax(min(100%,16.5rem),1fr))] items-stretch gap-4'>
          {cards.map((c) => (
            <EnvPipelineCard key={c.env.id} data={c} defaultEnv={defaultEnv} isGitless={isGitless} project={project} envBase={envBase} />
          ))}
        </div>
      )}

      <div className='grid flex-1 grid-cols-1 gap-5 lg:grid-cols-2'>
        <OverviewCard
          title='Open change requests'
          action={
            defaultEnv && others[0] ? (
              <Link href={`${envBase(others[0].id)}/merge`} className='text-primary hover:text-primary-hover text-body'>
                View all
              </Link>
            ) : undefined
          }
        >
          {pending.length === 0 ? (
            <div className='text-ink-4 px-5 py-3.5 text-body'>
              {others.length === 0
                ? 'Fork an environment to start a change.'
                : `Every environment is in sync with ${defaultEnv?.name ?? 'the default environment'}.`}
            </div>
          ) : (
            <ul className='divide-surface-sunken divide-y'>
              {pending.map(({ env, preview }) => {
                const n = isGitless ? preview!.changedFiles.length : preview!.aheadBy;
                const conflicts = !preview!.autoMergeable; // diverged alone can still merge cleanly
                return (
                  <li key={env.id}>
                    <Link
                      href={`${envBase(env.id)}/merge?target=${defaultEnv?.id ?? ''}`}
                      className='hover:bg-surface-subtle flex items-center gap-3 px-5 py-3.5 text-body transition-colors'
                    >
                      <Icons.merge className={cn('size-[19px] shrink-0', conflicts ? 'text-warning' : 'text-success')} />
                      <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
                        <div className='text-ink truncate font-medium'>
                          Merge {env.name} into {defaultEnv?.name}
                        </div>
                        <div className='text-ink-4 truncate text-xs'>
                          {env.branchName} → {defaultEnv?.branchName} · {plural(n, isGitless ? 'change' : 'commit')}
                        </div>
                      </div>
                      <span
                        className={cn(
                          'shrink-0 rounded-full px-2 py-0.5 text-label',
                          conflicts ? 'bg-warning-soft text-warning-text' : 'bg-success-soft text-success-text'
                        )}
                      >
                        {conflicts ? 'Conflicts' : 'Ready'}
                      </span>
                    </Link>
                  </li>
                );
              })}
            </ul>
          )}
        </OverviewCard>
        <ProjectActivityCard orgId={orgId} environments={environments} />
      </div>
    </div>
  );
}

const OVERVIEW_ROLE_ORDER: Record<EnvRole, number> = { production: 0, canary: 1, feature: 2, other: 3 };

/** Default (production) env first, then canaries, feature and other envs, each group by name. */
function overviewOrder<T extends { env: Environment; role: EnvRole }>(items: T[]): T[] {
  return items.toSorted(
    (a, b) => OVERVIEW_ROLE_ORDER[a.role] - OVERVIEW_ROLE_ORDER[b.role] || a.env.name.localeCompare(b.env.name)
  );
}
