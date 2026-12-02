'use client';

import type { ReactNode } from 'react';
import Link from 'next/link';
import { Icons } from '@/components/icons';
import {
  projectCommitUrl,
  projectGitInfo,
  providerLabel,
  type ProjectRepoFields,
  type RepoGitProvider
} from '@/features/platform/projects/lib/repo-url';
import { ACTION_BADGE, type ChangedResource } from '../lib/changed-resources';
import { KIND_ICON, resourceHref, useResourceInEnv } from './resource-diff-pane';
import type { MergeOutcome } from '../api/types';
import type { Environment } from '@/types/platform';
import { ServiceIcon } from '@/components/icons/type-icons';

/**
 * Merge applied — the centred success state shown after a `MERGED` (or `PULL_REQUEST`)
 * outcome: big status tile, one-line summary, the commit chip (git) or nothing (gitless — the
 * backend's synthetic `"gitless:<uuid>"` marker is never shown as if it were a commit), a "What
 * changed on <target>" list built from the preview snapshot taken right before merging, and three
 * follow-up action cards. The design's "Undo merge" card is omitted — there is no revert endpoint.
 */
export function MergeAppliedView({
  outcome,
  resources,
  source,
  target,
  project,
  projectBase,
  trafficPct,
  onDone
}: {
  outcome: Exclude<MergeOutcome, { status: 'CONFLICT' }>;
  resources: ChangedResource[];
  source: Environment;
  target: Environment;
  project?: ProjectRepoFields & { gitProvider: RepoGitProvider };
  projectBase: string;
  trafficPct: number | null;
  onDone: () => void;
}) {
  const isPr = outcome.status === 'PULL_REQUEST';
  const sha = outcome.status === 'MERGED' && !outcome.mergeCommitSha.startsWith('gitless:') ? outcome.mergeCommitSha : null;
  const commitUrl =
    sha && project ? projectCommitUrl(project, sha) : null;
  const targetBase = `${projectBase}/env/${target.id}`;

  const summary = isPr
    ? `The merge completes once the pull request is reviewed and merged on ${providerLabel(project?.gitProvider)}.`
    : `${source.name}'s changes are now live on ${target.name}${
        trafficPct != null ? (trafficPct === 100 ? ', serving all traffic' : ` for ${trafficPct}% of traffic`) : ''
      }. ${source.name} is unchanged and keeps its own history.`;

  return (
    <div className='mx-auto flex w-full max-w-[720px] flex-col gap-6 py-12 max-md:px-4'>
      <div className='flex flex-col items-center gap-3.5 text-center'>
      <span
        className={
          isPr
            ? 'bg-primary-soft text-primary-text inline-flex size-16 items-center justify-center rounded-full'
            : 'bg-success-soft text-success inline-flex size-16 items-center justify-center rounded-full'
        }
      >
        {isPr ? <Icons.pullRequest className='size-9' /> : <Icons.merge className='size-9' />}
      </span>
      <h2 className='text-ink text-3xl font-semibold tracking-tight'>
        {isPr ? `Pull request #${outcome.prNumber} opened` : `Merged into ${target.name}`}
      </h2>
      <p className='text-ink-3 max-w-[520px] text-sm leading-relaxed'>{summary}</p>
      <div className='text-ink-3 flex min-h-[22px] items-center gap-2 text-meta'>
        {sha &&
          (commitUrl ? (
            <a href={commitUrl} target='_blank' rel='noreferrer'>
              <ShaChip sha={sha} />
            </a>
          ) : (
            <ShaChip sha={sha} />
          ))}
        {isPr && (
          <a href={outcome.prUrl} target='_blank' rel='noreferrer' className='text-primary inline-flex items-center gap-1 font-medium'>
            <ServiceIcon
              url={outcome.prUrl}
              size={14}
              project={projectGitInfo(project)}
            />
            View pull request <Icons.externalLink className='size-3.5' />
          </a>
        )}
        <span>just now</span>
      </div>
      </div>

      {resources.length > 0 && (
        <section className='bg-card border-border flex flex-col rounded-card border'>
          <header className='border-border text-ink border-b px-5 py-3.5 text-sm font-semibold'>
            {isPr ? 'What the pull request changes' : `What changed on ${target.name}`}
          </header>
          <ul className='divide-surface-sunken divide-y'>
            {resources.map((r) => (
              <AppliedRow key={r.key} resource={r} target={target} projectBase={projectBase} />
            ))}
          </ul>
        </section>
      )}

      <div className='grid w-full grid-cols-1 gap-3 sm:grid-cols-3'>
        <ActionCard
          href={`${targetBase}/conversations`}
          icon={<Icons.activity className='text-primary size-[22px]' />}
          title='Watch conversations'
          hint={`See live results on ${target.name}`}
        />
        <ActionCard
          href={targetBase}
          icon={<Icons.dashboard className='text-brand size-[22px]' />}
          title={`Open ${target.name}`}
          hint='Agents, tools and traffic'
        />
        <button
          type='button'
          onClick={onDone}
          className='border-border bg-card hover:border-border-strong flex flex-col items-start gap-2 rounded-card border p-4 text-left transition-colors'
        >
          <Icons.diff className='text-ink-4 size-[22px]' />
          <span className='text-ink text-body-lg font-semibold'>Back to changes</span>
          <span className='text-ink-3 text-meta'>Preview {source.name} again</span>
        </button>
      </div>
    </div>
  );
}

function AppliedRow({ resource, target, projectBase }: { resource: ChangedResource; target: Environment; projectBase: string }) {
  const found = useResourceInEnv(target.id, resource.kind, resource.slug);
  const Icon = KIND_ICON[resource.kind];
  const href = resourceHref(projectBase, target.id, resource.kind, found.id);
  return (
    <li className='flex items-center gap-2.5 px-5 py-3 text-body'>
      <Icon className='text-primary size-[18px] shrink-0' />
      <span className={resource.kind === 'agent' ? 'text-ink' : 'text-ink font-mono'}>
        {found.name || resource.slug}
      </span>
      {resource.action && <span className='text-ink-4'>{ACTION_BADGE[resource.action].label}</span>}
      <div className='flex-1' />
      {href && (
        <Link href={href} className='text-primary hover:text-primary-hover text-meta'>
          View
        </Link>
      )}
    </li>
  );
}

function ActionCard({ href, icon, title, hint }: { href: string; icon: ReactNode; title: string; hint: string }) {
  return (
    <Link
      href={href}
      className='border-border bg-card hover:border-border-strong flex flex-col items-start gap-2 rounded-card border p-4 transition-colors'
    >
      {icon}
      <span className='text-ink text-body-lg font-semibold'>{title}</span>
      <span className='text-ink-3 text-meta'>{hint}</span>
    </Link>
  );
}


function ShaChip({ sha }: { sha: string }) {
  return <span className='bg-surface-sunken text-ink-3 rounded-badge px-2 py-0.5 font-mono'>{sha.slice(0, 7)}</span>;
}
